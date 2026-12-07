package com.interviewreplay.pipeline;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.aliyun.oss.OSSException;
import com.interviewreplay.common.AnalysisStatus;
import com.interviewreplay.common.EditSource;
import com.interviewreplay.common.JobStage;
import com.interviewreplay.common.JobStatus;
import com.interviewreplay.common.JobType;
import com.interviewreplay.common.SegmentStatus;
import com.interviewreplay.config.OssProperties;
import com.interviewreplay.entity.AnalysisJob;
import com.interviewreplay.entity.InterviewRecord;
import com.interviewreplay.entity.TranscriptSegment;
import com.interviewreplay.integration.asr.AsrClient;
import com.interviewreplay.integration.asr.AsrSegment;
import com.interviewreplay.integration.asr.AsrTaskResult;
import com.interviewreplay.integration.asr.AsrTaskStatus;
import com.interviewreplay.integration.llm.LlmClient;
import com.interviewreplay.integration.llm.ProofreadResult;
import com.interviewreplay.integration.llm.TranscriptPatch;
import com.interviewreplay.integration.media.AudioPreprocessor;
import com.interviewreplay.integration.media.AudioProcessResult;
import com.interviewreplay.integration.storage.AudioStorageService;
import com.interviewreplay.integration.storage.PresignedUrlResult;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;

class StageOneExecutorDedupTest {

    private InMemoryPipelineStore store;
    private AudioStorageService storageService;
    private AudioPreprocessor preprocessor;
    private AsrClient asrClient;
    private LlmClient llmClient;
    private ContentDedupLockService lockService;
    private StageOneExecutor executor;

    @BeforeEach
    void setUp() {
        store = new InMemoryPipelineStore();
        storageService = mock(AudioStorageService.class);
        preprocessor = mock(AudioPreprocessor.class);
        asrClient = mock(AsrClient.class);
        llmClient = mock(LlmClient.class);
        lockService = mock(ContentDedupLockService.class);
        when(lockService.isEnabled()).thenReturn(true);
        when(lockService.tryAcquire(anyLong(), anyString(), anyLong()))
                .thenAnswer(inv -> ContentDedupLockService.LockHandle.acquired(
                        "lock:" + inv.getArgument(0) + ":" + inv.getArgument(1) + ":" + inv.getArgument(2),
                        new Object()));

        OssProperties ossProperties = new OssProperties();
        PlatformTransactionManager txManager = InMemoryPipelineStore.newTransactionManager();
        executor = new StageOneExecutor(
                store, storageService, preprocessor, asrClient, llmClient, ossProperties, txManager, lockService);
        executor.setAsrPollingConfig(0L, 5);
    }

    @Test
    void serialSameAudioWithoutManualEditsReusesFullyWithZeroExternalCalls() throws Exception {
        stubFullPipeline();
        InterviewRecord first = saveInterview(1L, "md5-same-1", 102400L, "interviews/1/original/a.mp3");
        AnalysisJob job1 = insertJob(first.getId(), JobType.TRANSCRIBE_AND_PROOFREAD);
        executor.executeTranscribeAndProofread(job1.getId(), true);

        assertThat(store.findJobById(job1.getId()).getStatus()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(store.findInterviewById(first.getId()).getAnalysisStatus())
                .isEqualTo(AnalysisStatus.READY_FOR_EXTRACT);

        // Second upload with same userId + md5 + fileSize
        InterviewRecord second = saveInterview(1L, "md5-same-1", 102400L, "interviews/2/original/a.mp3");
        AnalysisJob job2 = insertJob(second.getId(), JobType.TRANSCRIBE_AND_PROOFREAD);
        executor.executeTranscribeAndProofread(job2.getId(), true);

        InterviewRecord updatedSecond = store.findInterviewById(second.getId());
        assertThat(store.findJobById(job2.getId()).getStatus()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(updatedSecond.getAnalysisStatus()).isEqualTo(AnalysisStatus.READY_FOR_EXTRACT);
        assertThat(updatedSecond.getNormalizedAudioKey())
                .isNotBlank()
                .isNotEqualTo(store.findInterviewById(first.getId()).getNormalizedAudioKey());
        assertThat(updatedSecond.getTranscriptVersion()).isEqualTo(1);
        assertThat(store.listTranscriptSegments(second.getId())).hasSize(2);

        // External calls only happened ONCE (for first interview), zero for second
        verify(preprocessor, times(1)).normalizeToMono16kMp3(any());
        verify(asrClient, times(1)).submitTask(anyString());
        verify(llmClient, times(1)).proofreadTranscript(any());
        verify(storageService, times(1)).copyObject(
                eq(store.findInterviewById(first.getId()).getNormalizedAudioKey()),
                eq(updatedSecond.getNormalizedAudioKey()));
        verify(lockService, times(2)).releaseSafely(any());
    }

    @Test
    void sourceWithManualOrMergedOrDeletedEditsRestoresRawAndRunsOnlyLlmProofread() {
        InterviewRecord source = saveInterview(1L, "md5-manual-1", 204800L, "interviews/1/original/b.mp3");
        source.setAnalysisStatus(AnalysisStatus.COMPLETED);
        source.setNormalizedAudioKey("interviews/1/normalized/src.mp3");
        source.setAudioDurationMs(60_000L);
        source.setSpeakerMappingJson(java.util.Map.of("0", "面试官"));

        TranscriptSegment seg1 = buildSegment(1, "0", "原始文本1", "人工修改文本1", EditSource.MANUAL, SegmentStatus.ACTIVE);
        TranscriptSegment seg2 = buildSegment(2, "1", "原始文本2", "已合并文本", EditSource.AI, SegmentStatus.MERGED);
        seg2.setMergedIntoSeqId(1);
        TranscriptSegment seg3 = buildSegment(3, "0", "原始文本3", "已删除文本", EditSource.RAW, SegmentStatus.DELETED);
        store.seedSegments(source.getId(), List.of(seg1, seg2, seg3));

        when(llmClient.proofreadTranscript(any())).thenReturn(new ProofreadResult(
                List.of(new TranscriptPatch(1, "0", "AI校对文本1")), 50, 20));

        InterviewRecord target = saveInterview(1L, "md5-manual-1", 204800L, "interviews/2/original/b.mp3");
        AnalysisJob job = insertJob(target.getId(), JobType.TRANSCRIBE_AND_PROOFREAD);

        executor.executeTranscribeAndProofread(job.getId(), true);

        InterviewRecord updatedTarget = store.findInterviewById(target.getId());
        assertThat(store.findJobById(job.getId()).getStatus()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(updatedTarget.getAnalysisStatus()).isEqualTo(AnalysisStatus.READY_FOR_EXTRACT);
        assertThat(updatedTarget.getSpeakerMappingJson()).isNull();

        List<TranscriptSegment> targetSegs = store.listTranscriptSegments(target.getId());
        assertThat(targetSegs).hasSize(3);
        assertThat(targetSegs.get(0).getEditedText()).isEqualTo("AI校对文本1");
        assertThat(targetSegs.get(0).getEditSource()).isEqualTo(EditSource.AI);
        assertThat(targetSegs.get(1).getEditedText()).isEqualTo("原始文本2");
        assertThat(targetSegs.get(1).getStatus()).isEqualTo(SegmentStatus.ACTIVE);
        assertThat(targetSegs.get(1).getMergedIntoSeqId()).isNull();
        assertThat(targetSegs.get(2).getEditedText()).isEqualTo("原始文本3");
        assertThat(targetSegs.get(2).getStatus()).isEqualTo(SegmentStatus.ACTIVE);

        verify(preprocessor, never()).normalizeToMono16kMp3(any());
        verify(asrClient, never()).submitTask(anyString());
        verify(llmClient, times(1)).proofreadTranscript(any());
        verify(storageService, times(1)).copyObject(eq("interviews/1/normalized/src.mp3"), anyString());
    }

    @Test
    void differentUsersDoNotReuseEachOthersArtifacts() throws Exception {
        stubFullPipeline();
        InterviewRecord user1 = saveInterview(1L, "md5-shared", 10000L, "interviews/1/original/u1.mp3");
        AnalysisJob job1 = insertJob(user1.getId(), JobType.TRANSCRIBE_AND_PROOFREAD);
        executor.executeTranscribeAndProofread(job1.getId(), true);

        InterviewRecord user2 = saveInterview(2L, "md5-shared", 10000L, "interviews/2/original/u2.mp3");
        AnalysisJob job2 = insertJob(user2.getId(), JobType.TRANSCRIBE_AND_PROOFREAD);
        executor.executeTranscribeAndProofread(job2.getId(), true);

        verify(preprocessor, times(2)).normalizeToMono16kMp3(any());
        verify(asrClient, times(2)).submitTask(anyString());
        verify(storageService, never()).copyObject(anyString(), anyString());
    }

    @Test
    void lockBusyThrowsRetryableExceptionInMqModeAndFailsRetryablyInThreadPoolMode() {
        when(lockService.tryAcquire(anyLong(), anyString(), anyLong()))
                .thenReturn(ContentDedupLockService.LockHandle.busy("lock:1:md5-busy:5000"));

        InterviewRecord rec1 = saveInterview(1L, "md5-busy", 5000L, "interviews/1/original/c.mp3");
        AnalysisJob job1 = insertJob(rec1.getId(), JobType.TRANSCRIBE_AND_PROOFREAD);
        assertThatThrownBy(() -> executor.executeTranscribeAndProofread(job1.getId(), true))
                .isInstanceOf(ContentDedupLockBusyException.class);

        InterviewRecord rec2 = saveInterview(1L, "md5-busy", 5000L, "interviews/2/original/c.mp3");
        AnalysisJob job2 = insertJob(rec2.getId(), JobType.TRANSCRIBE_AND_PROOFREAD);
        executor.executeTranscribeAndProofread(job2.getId(), false);
        assertThat(store.findJobById(job2.getId()).getStatus()).isEqualTo(JobStatus.FAILED);
        assertThat(store.findInterviewById(rec2.getId()).getAnalysisStatus())
                .isEqualTo(AnalysisStatus.TRANSCRIBE_FAILED);

        verify(preprocessor, never()).normalizeToMono16kMp3(any());
        verify(asrClient, never()).submitTask(anyString());
    }

    @Test
    void redisUnavailableDegradesToFullPipelineSuccessfully() throws Exception {
        stubFullPipeline();
        when(lockService.tryAcquire(anyLong(), anyString(), anyLong()))
                .thenReturn(ContentDedupLockService.LockHandle.degraded("lock:1:md5-deg:5000"));

        InterviewRecord rec = saveInterview(1L, "md5-deg", 5000L, "interviews/1/original/d.mp3");
        AnalysisJob job = insertJob(rec.getId(), JobType.TRANSCRIBE_AND_PROOFREAD);

        executor.executeTranscribeAndProofread(job.getId(), true);

        assertThat(store.findJobById(job.getId()).getStatus()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(store.findInterviewById(rec.getId()).getAnalysisStatus())
                .isEqualTo(AnalysisStatus.READY_FOR_EXTRACT);
        verify(preprocessor, times(1)).normalizeToMono16kMp3(any());
    }

    @Test
    void copyObjectNoSuchKeyFallsBackToFullPipeline() throws Exception {
        stubFullPipeline();
        InterviewRecord source = saveInterview(1L, "md5-nosuchkey", 9999L, "interviews/1/original/e.mp3");
        source.setAnalysisStatus(AnalysisStatus.READY_FOR_EXTRACT);
        source.setNormalizedAudioKey("interviews/1/normalized/deleted.mp3");
        store.seedSegments(source.getId(), List.of(
                buildSegment(1, "0", "raw", "edited", EditSource.AI, SegmentStatus.ACTIVE)));

        OSSException noSuchKey = mock(OSSException.class);
        when(noSuchKey.getErrorCode()).thenReturn("NoSuchKey");
        doThrow(noSuchKey).when(storageService).copyObject(eq("interviews/1/normalized/deleted.mp3"), anyString());

        InterviewRecord target = saveInterview(1L, "md5-nosuchkey", 9999L, "interviews/2/original/e.mp3");
        AnalysisJob job = insertJob(target.getId(), JobType.TRANSCRIBE_AND_PROOFREAD);

        executor.executeTranscribeAndProofread(job.getId(), true);

        assertThat(store.findJobById(job.getId()).getStatus()).isEqualTo(JobStatus.SUCCEEDED);
        verify(preprocessor, times(1)).normalizeToMono16kMp3(any());
        verify(asrClient, times(1)).submitTask(anyString());
    }

    @Test
    void cleansUpOrphanCopiedObjectWhenTargetDeletedBeforeDbCommit() {
        InterviewRecord source = saveInterview(1L, "md5-orphan", 7777L, "interviews/1/original/f.mp3");
        source.setAnalysisStatus(AnalysisStatus.READY_FOR_EXTRACT);
        source.setNormalizedAudioKey("interviews/1/normalized/src.mp3");
        store.seedSegments(source.getId(), List.of(
                buildSegment(1, "0", "raw", "edited", EditSource.AI, SegmentStatus.ACTIVE)));

        InterviewRecord target = saveInterview(1L, "md5-orphan", 7777L, "interviews/2/original/f.mp3");
        AnalysisJob job = insertJob(target.getId(), JobType.TRANSCRIBE_AND_PROOFREAD);

        // Simulate target deleted right after copyObject succeeds, before DB commit
        doAnswer(inv -> {
            store.markInterviewDeleted(target.getId());
            return null;
        }).when(storageService).copyObject(eq("interviews/1/normalized/src.mp3"), anyString());

        executor.executeTranscribeAndProofread(job.getId(), true);

        ArgumentCaptor<String> copiedKeyCaptor = ArgumentCaptor.forClass(String.class);
        verify(storageService).copyObject(eq("interviews/1/normalized/src.mp3"), copiedKeyCaptor.capture());
        verify(storageService).deleteIfExists(copiedKeyCaptor.getValue());
        assertThat(store.findJobById(job.getId()).getStatus()).isEqualTo(JobStatus.CANCELLED);
    }

    @Test
    void doesNotDeleteCommittedCopiedObjectWhenSubsequentProofreadFails() {
        InterviewRecord source = saveInterview(1L, "md5-committed", 8888L, "interviews/1/original/g.mp3");
        source.setAnalysisStatus(AnalysisStatus.READY_FOR_EXTRACT);
        source.setNormalizedAudioKey("interviews/1/normalized/src.mp3");
        store.seedSegments(source.getId(), List.of(
                buildSegment(1, "0", "raw", "manual-edit", EditSource.MANUAL, SegmentStatus.ACTIVE)));

        when(llmClient.proofreadTranscript(any())).thenThrow(new IllegalStateException("LLM 500 error"));

        InterviewRecord target = saveInterview(1L, "md5-committed", 8888L, "interviews/2/original/g.mp3");
        AnalysisJob job = insertJob(target.getId(), JobType.TRANSCRIBE_AND_PROOFREAD);

        executor.executeTranscribeAndProofread(job.getId(), false);

        assertThat(store.findJobById(job.getId()).getStatus()).isEqualTo(JobStatus.FAILED);
        assertThat(store.findInterviewById(target.getId()).getAnalysisStatus())
                .isEqualTo(AnalysisStatus.PROOFREAD_FAILED);
        assertThat(store.findInterviewById(target.getId()).getNormalizedAudioKey()).isNotBlank();
        // Crucial invariant: committed normalizedAudioKey must NEVER be deleted
        verify(storageService, never()).deleteIfExists(anyString());
    }

    @Test
    void legacyWithoutMd5AndProofreadOnlyAndResumeAsrDoNotAcquireDedupLock() throws Exception {
        stubFullPipeline();

        // 1. Legacy record without MD5
        InterviewRecord legacy = saveInterview(1L, null, null, "interviews/1/original/legacy.mp3");
        AnalysisJob job1 = insertJob(legacy.getId(), JobType.TRANSCRIBE_AND_PROOFREAD);
        executor.executeTranscribeAndProofread(job1.getId(), true);
        assertThat(store.findJobById(job1.getId()).getStatus()).isEqualTo(JobStatus.SUCCEEDED);

        // 2. executeProofreadOnly
        AnalysisJob job2 = insertJob(legacy.getId(), JobType.PROOFREAD_ONLY);
        executor.executeProofreadOnly(job2.getId(), true);
        assertThat(store.findJobById(job2.getId()).getStatus()).isEqualTo(JobStatus.SUCCEEDED);

        // 3. executeResumeAsrPolling
        AnalysisJob job3 = insertJob(legacy.getId(), JobType.TRANSCRIBE_AND_PROOFREAD);
        job3.setExternalTaskId("asr-task-1");
        executor.executeResumeAsrPolling(job3.getId(), true);
        assertThat(store.findJobById(job3.getId()).getStatus()).isEqualTo(JobStatus.SUCCEEDED);

        verify(lockService, never()).tryAcquire(anyLong(), anyString(), anyLong());
    }

    private void stubFullPipeline() throws IOException {
        when(storageService.downloadToTempFile(anyString(), anyString())).thenAnswer(inv -> {
            Path p = Files.createTempFile("dedup-dl-", ".mp3");
            Files.writeString(p, "raw-audio");
            return p;
        });
        when(preprocessor.normalizeToMono16kMp3(any())).thenAnswer(inv -> {
            Path p = Files.createTempFile("dedup-norm-", ".mp3");
            Files.writeString(p, "norm-audio");
            return new AudioProcessResult(p, 30_000L, 16000, true);
        });
        when(storageService.generatePresignedUrl(anyString(), any(Duration.class)))
                .thenReturn(new PresignedUrlResult("https://mock/audio.mp3", OffsetDateTime.now().plusHours(1)));
        when(asrClient.submitTask(anyString())).thenReturn("asr-task-1");
        when(asrClient.queryTask("asr-task-1")).thenReturn(new AsrTaskResult(
                AsrTaskStatus.SUCCEEDED,
                List.of(
                        new AsrSegment(1, "0", 0L, 1000L, "你好"),
                        new AsrSegment(2, "1", 1000L, 2500L, "你好面试官")),
                null));
        when(llmClient.proofreadTranscript(any())).thenReturn(new ProofreadResult(List.of(), 10, 5));
    }

    private InterviewRecord saveInterview(Long userId, String md5, Long fileSize, String originalKey) {
        InterviewRecord record = new InterviewRecord();
        record.setUserId(userId);
        record.setCompany("DedupCo");
        record.setPosition("Java");
        record.setRoundName("一面");
        record.setAnalysisStatus(AnalysisStatus.TRANSCODING);
        record.setOriginalAudioKey(originalKey);
        record.setAudioMd5(md5);
        record.setAudioFileSize(fileSize);
        return store.saveInterview(record);
    }

    private AnalysisJob insertJob(Long interviewId, JobType type) {
        AnalysisJob job = new AnalysisJob();
        job.setInterviewId(interviewId);
        job.setJobType(type);
        job.setStatus(JobStatus.QUEUED);
        job.setCurrentStage(JobStage.TRANSCODING);
        job.setCreatedAt(LocalDateTime.now());
        store.insertJob(job);
        return job;
    }

    private static TranscriptSegment buildSegment(
            int seqId, String speaker, String raw, String edited, EditSource source, SegmentStatus status) {
        TranscriptSegment seg = new TranscriptSegment();
        seg.setSeqId(seqId);
        seg.setStartMs((seqId - 1) * 1000L);
        seg.setEndMs(seqId * 1000L);
        seg.setRawSpeakerId(speaker);
        seg.setSpeakerId(speaker);
        seg.setRawText(raw);
        seg.setEditedText(edited);
        seg.setEditSource(source);
        seg.setStatus(status);
        return seg;
    }
}
