package com.interviewreplay.pipeline;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.interviewreplay.common.AnalysisStatus;
import com.interviewreplay.common.EditSource;
import com.interviewreplay.common.JobStage;
import com.interviewreplay.common.JobStatus;
import com.interviewreplay.common.JobType;
import com.interviewreplay.common.MqSendStatus;
import com.interviewreplay.common.QaCategory;
import com.interviewreplay.common.SegmentStatus;
import com.interviewreplay.config.AnalysisRecoveryProperties;
import com.interviewreplay.config.OssProperties;
import com.interviewreplay.entity.AnalysisJob;
import com.interviewreplay.entity.InterviewRecord;
import com.interviewreplay.entity.TranscriptSegment;
import com.interviewreplay.integration.asr.AsrClient;
import com.interviewreplay.integration.asr.AsrSegment;
import com.interviewreplay.integration.asr.AsrTaskResult;
import com.interviewreplay.integration.asr.AsrTaskStatus;
import com.interviewreplay.integration.llm.ExtractedQa;
import com.interviewreplay.integration.llm.LlmClient;
import com.interviewreplay.integration.llm.ProofreadResult;
import com.interviewreplay.integration.llm.QaExtractResult;
import com.interviewreplay.integration.llm.TranscriptPatch;
import com.interviewreplay.integration.media.AudioPreprocessor;
import com.interviewreplay.integration.media.AudioProcessResult;
import com.interviewreplay.integration.storage.AudioStorageService;
import com.interviewreplay.integration.storage.PresignedUrlResult;
import java.io.InputStream;
import java.net.SocketTimeoutException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.web.client.ResourceAccessException;

class StageOneCheckpointTest {

    private InMemoryPipelineStore store;
    private AudioStorageService storageService;
    private AudioPreprocessor preprocessor;
    private AsrClient asrClient;
    private LlmClient llmClient;
    private JobLeaseHeartbeatManager heartbeatManager;
    private StageOneExecutor stageOneExecutor;
    private StageTwoExecutor stageTwoExecutor;

    @BeforeEach
    void setUp() {
        store = new InMemoryPipelineStore();
        storageService = mock(AudioStorageService.class);
        preprocessor = mock(AudioPreprocessor.class);
        asrClient = mock(AsrClient.class);
        llmClient = mock(LlmClient.class);
        AnalysisRecoveryProperties recoveryProperties = new AnalysisRecoveryProperties();
        heartbeatManager = new JobLeaseHeartbeatManager(store, recoveryProperties, false);
        PlatformTransactionManager txManager = InMemoryPipelineStore.newTransactionManager();
        stageOneExecutor = new StageOneExecutor(
                store,
                storageService,
                preprocessor,
                asrClient,
                llmClient,
                new OssProperties(),
                txManager,
                new NoopContentDedupLockService(),
                heartbeatManager);
        stageOneExecutor.setAsrPollingConfig(0L, 5);
        stageTwoExecutor = new StageTwoExecutor(store, llmClient, txManager, heartbeatManager);
    }

    @Test
    void checkpoint2SkipsTranscodeAndAsrWhenRawTranscriptAlreadyPersisted() throws Exception {
        InterviewRecord record = saveInterview(AnalysisStatus.PROOFREADING, "interviews/1/raw/a.mp3");
        record.setNormalizedAudioKey("interviews/1/normalized/existing.mp3");
        record.setAudioDurationMs(60_000L);
        record.setTranscriptVersion(1);
        store.seedSegments(record.getId(), List.of(rawSegment(record.getId(), 1, "哈喽你好")));

        AnalysisJob job = insertQueuedJob(record.getId(), JobType.TRANSCRIBE_AND_PROOFREAD, JobStage.PROOFREADING);
        Integer version = store.claimQueuedJobWithLease(
                job.getId(), JobStage.TRANSCODING, LocalDateTime.now(), LocalDateTime.now().plusMinutes(5));

        when(llmClient.proofreadTranscript(any())).thenReturn(new ProofreadResult(
                List.of(new TranscriptPatch(1, "0", "你好")), 100, 40));

        stageOneExecutor.executeTranscribeAndProofread(job.getId(), true, version);

        verify(preprocessor, never()).normalizeToMono16kMp3(any());
        verify(storageService, never()).doesObjectExist(anyString());
        verify(asrClient, never()).submitTask(anyString());
        verify(asrClient, never()).queryTask(anyString());
        verify(llmClient, times(1)).proofreadTranscript(any());

        assertThat(store.findJobById(job.getId()).getStatus()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(store.findInterviewById(record.getId()).getAnalysisStatus())
                .isEqualTo(AnalysisStatus.READY_FOR_EXTRACT);
        assertThat(store.listTranscriptSegments(record.getId()).getFirst().getEditedText()).isEqualTo("你好");
        assertThat(heartbeatManager.activeCount()).isZero();
    }

    @Test
    void checkpoint1SkipsFfmpegWhenNormalizedObjectExistsInOss() throws Exception {
        InterviewRecord record = saveInterview(AnalysisStatus.TRANSCRIBING, "interviews/2/raw/a.mp3");
        record.setNormalizedAudioKey("interviews/2/normalized/cached.mp3");
        record.setAudioDurationMs(45_000L);
        AnalysisJob job = insertQueuedJob(record.getId(), JobType.TRANSCRIBE_AND_PROOFREAD, JobStage.TRANSCODING);
        Integer version = store.claimQueuedJobWithLease(
                job.getId(), JobStage.TRANSCODING, LocalDateTime.now(), LocalDateTime.now().plusMinutes(5));

        when(storageService.doesObjectExist("interviews/2/normalized/cached.mp3")).thenReturn(true);
        when(storageService.generatePresignedUrl(anyString(), any(Duration.class)))
                .thenReturn(new PresignedUrlResult("https://oss/cached.mp3", OffsetDateTime.now().plusHours(1)));
        when(asrClient.submitTask("https://oss/cached.mp3")).thenReturn("asr-cp1-1");
        when(asrClient.queryTask("asr-cp1-1")).thenReturn(new AsrTaskResult(
                AsrTaskStatus.SUCCEEDED, List.of(new AsrSegment(1, "0", 0L, 2000L, "测试语音")), null));
        when(llmClient.proofreadTranscript(any())).thenReturn(new ProofreadResult(List.of(), 50, 20));

        stageOneExecutor.executeTranscribeAndProofread(job.getId(), true, version);

        verify(storageService, times(1)).doesObjectExist("interviews/2/normalized/cached.mp3");
        verify(preprocessor, never()).normalizeToMono16kMp3(any());
        verify(asrClient, times(1)).submitTask("https://oss/cached.mp3");
        verify(llmClient, times(1)).proofreadTranscript(any());
        assertThat(store.findJobById(job.getId()).getStatus()).isEqualTo(JobStatus.SUCCEEDED);
    }

    @Test
    void checkpoint1SelfHealsWhenOssObjectExplicitlyMissing() throws Exception {
        InterviewRecord record = saveInterview(AnalysisStatus.TRANSCRIBING, "interviews/3/raw/a.mp3");
        record.setNormalizedAudioKey("interviews/3/normalized/stale-missing.mp3");
        record.setAudioDurationMs(45_000L);
        AnalysisJob job = insertQueuedJob(record.getId(), JobType.TRANSCRIBE_AND_PROOFREAD, JobStage.TRANSCODING);
        Integer version = store.claimQueuedJobWithLease(
                job.getId(), JobStage.TRANSCODING, LocalDateTime.now(), LocalDateTime.now().plusMinutes(5));

        Path dl = Files.createTempFile("cp1-heal-dl-", ".mp3");
        Path norm = Files.createTempFile("cp1-heal-norm-", ".mp3");
        Files.writeString(norm, "mp3-bytes");

        when(storageService.doesObjectExist("interviews/3/normalized/stale-missing.mp3")).thenReturn(false);
        when(storageService.downloadToTempFile("interviews/3/raw/a.mp3", ".mp3")).thenReturn(dl);
        when(preprocessor.normalizeToMono16kMp3(dl)).thenReturn(new AudioProcessResult(norm, 30_000L, 16000, true));
        when(storageService.generatePresignedUrl(anyString(), any(Duration.class)))
                .thenReturn(new PresignedUrlResult("https://oss/rebuilt.mp3", OffsetDateTime.now().plusHours(1)));
        when(asrClient.submitTask("https://oss/rebuilt.mp3")).thenReturn("asr-heal-1");
        when(asrClient.queryTask("asr-heal-1")).thenReturn(new AsrTaskResult(
                AsrTaskStatus.SUCCEEDED, List.of(new AsrSegment(1, "0", 0L, 1000L, "自愈成功")), null));
        when(llmClient.proofreadTranscript(any())).thenReturn(new ProofreadResult(List.of(), 30, 10));

        stageOneExecutor.executeTranscribeAndProofread(job.getId(), true, version);

        verify(preprocessor, times(1)).normalizeToMono16kMp3(dl);
        verify(storageService, times(1)).upload(anyString(), any(InputStream.class), anyLong(), anyString());
        assertThat(store.findInterviewById(record.getId()).getNormalizedAudioKey())
                .isNotNull()
                .isNotEqualTo("interviews/3/normalized/stale-missing.mp3");
        assertThat(store.findJobById(job.getId()).getStatus()).isEqualTo(JobStatus.SUCCEEDED);
    }

    @Test
    void checkpoint1DoesNotClearPointerOrRerunFfmpegOnOssNetworkException() throws Exception {
        InterviewRecord record = saveInterview(AnalysisStatus.TRANSCRIBING, "interviews/4/raw/a.mp3");
        record.setNormalizedAudioKey("interviews/4/normalized/existing.mp3");
        AnalysisJob job = insertQueuedJob(record.getId(), JobType.TRANSCRIBE_AND_PROOFREAD, JobStage.TRANSCODING);
        Integer version = store.claimQueuedJobWithLease(
                job.getId(), JobStage.TRANSCODING, LocalDateTime.now(), LocalDateTime.now().plusMinutes(5));

        when(storageService.doesObjectExist("interviews/4/normalized/existing.mp3"))
                .thenThrow(new RuntimeException("OSS timeout", new SocketTimeoutException("read timed out")));

        assertThatThrownBy(() -> stageOneExecutor.executeTranscribeAndProofread(job.getId(), true, version))
                .isInstanceOf(RetryablePipelineException.class);

        verify(preprocessor, never()).normalizeToMono16kMp3(any());
        assertThat(store.findInterviewById(record.getId()).getNormalizedAudioKey())
                .isEqualTo("interviews/4/normalized/existing.mp3");
    }

    @Test
    void staleVersionConsumerIsFencedAndDoesNotOverwriteNewConsumerInStageOneOrStageTwo() throws Exception {
        // Stage 1 split-brain fencing during proofread commit
        InterviewRecord record = saveInterview(AnalysisStatus.PROOFREADING, "interviews/5/raw/a.mp3");
        record.setNormalizedAudioKey("interviews/5/normalized/norm.mp3");
        record.setTranscriptVersion(1);
        store.seedSegments(record.getId(), List.of(rawSegment(record.getId(), 1, "原始句子")));

        AnalysisJob job = insertQueuedJob(record.getId(), JobType.TRANSCRIBE_AND_PROOFREAD, JobStage.PROOFREADING);
        Integer oldVersion = store.claimQueuedJobWithLease(
                job.getId(), JobStage.PROOFREADING, LocalDateTime.now(), LocalDateTime.now().plusMinutes(5));

        when(llmClient.proofreadTranscript(any())).thenAnswer(inv -> {
            // Simulate LeaseReaper reclaiming and new consumer taking over with version + 2
            AnalysisJob current = store.findJobById(job.getId());
            current.setExecutionVersion(oldVersion + 2);
            return new ProofreadResult(List.of(new TranscriptPatch(1, "0", "旧消费者覆盖文本")), 10, 5);
        });

        stageOneExecutor.executeTranscribeAndProofread(job.getId(), true, oldVersion);

        // Old consumer write must be rejected: job remains RUNNING at new version, segment untouched.
        assertThat(store.findJobById(job.getId()).getStatus()).isEqualTo(JobStatus.RUNNING);
        assertThat(store.findJobById(job.getId()).getExecutionVersion()).isEqualTo(oldVersion + 2);
        assertThat(store.listTranscriptSegments(record.getId()).getFirst().getEditedText()).isEqualTo("原始句子");
        assertThat(store.findInterviewById(record.getId()).getAnalysisStatus()).isEqualTo(AnalysisStatus.PROOFREADING);

        // Stage 2 split-brain fencing during QA replace
        InterviewRecord record2 = saveInterview(AnalysisStatus.EXTRACTING, "interviews/6/raw/a.mp3");
        record2.setTranscriptVersion(1);
        store.seedSegments(record2.getId(), List.of(rawSegment(record2.getId(), 1, "介绍一下 Redis")));
        AnalysisJob qaJob = insertQueuedJob(record2.getId(), JobType.EXTRACT_QA, JobStage.EXTRACTING);
        qaJob.setInputTranscriptVersion(1);
        Integer oldQaVersion = store.claimQueuedJobWithLease(
                qaJob.getId(), JobStage.EXTRACTING, LocalDateTime.now(), LocalDateTime.now().plusMinutes(5));

        when(llmClient.extractQaList(any())).thenAnswer(inv -> {
            store.findJobById(qaJob.getId()).setExecutionVersion(oldQaVersion + 2);
            return new QaExtractResult(
                    List.of(new ExtractedQa(QaCategory.FUNDAMENTALS, "Redis 架构", "单线程模型", 1, 1)),
                    100, 50, "stop");
        });

        stageTwoExecutor.executeExtractQa(qaJob.getId(), true, oldQaVersion);

        assertThat(store.findJobById(qaJob.getId()).getStatus()).isEqualTo(JobStatus.RUNNING);
        assertThat(store.listQas(record2.getId())).isEmpty();
        assertThat(store.findInterviewById(record2.getId()).getAnalysisStatus()).isEqualTo(AnalysisStatus.EXTRACTING);
    }

    @Test
    void staleVersionConsumerCleansUpOrphanOssObjectWhenTranscodeCommitFenced() throws Exception {
        InterviewRecord record = saveInterview(AnalysisStatus.TRANSCODING, "interviews/7/raw/a.mp3");
        AnalysisJob job = insertQueuedJob(record.getId(), JobType.TRANSCRIBE_AND_PROOFREAD, JobStage.TRANSCODING);
        Integer oldVersion = store.claimQueuedJobWithLease(
                job.getId(), JobStage.TRANSCODING, LocalDateTime.now(), LocalDateTime.now().plusMinutes(5));

        Path dl = Files.createTempFile("orphan-dl-", ".mp3");
        Path norm = Files.createTempFile("orphan-norm-", ".mp3");
        Files.writeString(norm, "bytes");

        when(storageService.downloadToTempFile("interviews/7/raw/a.mp3", ".mp3")).thenReturn(dl);
        when(preprocessor.normalizeToMono16kMp3(dl)).thenAnswer(inv -> {
            // Takeover happens right before upload completes
            store.findJobById(job.getId()).setExecutionVersion(oldVersion + 2);
            return new AudioProcessResult(norm, 10_000L, 16000, true);
        });

        stageOneExecutor.executeTranscribeAndProofread(job.getId(), true, oldVersion);

        // Since shouldAbort runs right after normalizeToMono16kMp3, upload is skipped cleanly and job is untouched.
        verify(storageService, never()).upload(anyString(), any(InputStream.class), anyLong(), anyString());
        assertThat(store.findJobById(job.getId()).getStatus()).isEqualTo(JobStatus.RUNNING);
        assertThat(store.findJobById(job.getId()).getExecutionVersion()).isEqualTo(oldVersion + 2);
    }

    @Test
    void llm503RetryAfterRawTranscriptPersistedSkipsFfmpegAndAsrOnSecondAttempt() throws Exception {
        InterviewRecord record = saveInterview(AnalysisStatus.TRANSCODING, "interviews/8/raw/a.mp3");
        AnalysisJob job = insertQueuedJob(record.getId(), JobType.TRANSCRIBE_AND_PROOFREAD, JobStage.TRANSCODING);

        Path dl = Files.createTempFile("retry-cp2-dl-", ".mp3");
        Path norm = Files.createTempFile("retry-cp2-norm-", ".mp3");
        Files.writeString(norm, "bytes");

        when(storageService.downloadToTempFile("interviews/8/raw/a.mp3", ".mp3")).thenReturn(dl);
        when(preprocessor.normalizeToMono16kMp3(dl)).thenReturn(new AudioProcessResult(norm, 15_000L, 16000, true));
        when(storageService.generatePresignedUrl(anyString(), any(Duration.class)))
                .thenReturn(new PresignedUrlResult("https://oss/norm8.mp3", OffsetDateTime.now().plusHours(1)));
        when(asrClient.submitTask("https://oss/norm8.mp3")).thenReturn("asr-8");
        when(asrClient.queryTask("asr-8")).thenReturn(new AsrTaskResult(
                AsrTaskStatus.SUCCEEDED, List.of(new AsrSegment(1, "0", 0L, 1000L, "你好")), null));
        when(llmClient.proofreadTranscript(any()))
                .thenThrow(new ResourceAccessException("503 Service Unavailable"))
                .thenReturn(new ProofreadResult(List.of(), 20, 10));

        // Attempt 1: FFmpeg + ASR succeed, LLM 503 throws retryable -> consumer releases job to QUEUED.
        Integer v1 = store.claimQueuedJobWithLease(
                job.getId(), JobStage.TRANSCODING, LocalDateTime.now(), LocalDateTime.now().plusMinutes(5));
        assertThatThrownBy(() -> stageOneExecutor.executeTranscribeAndProofread(job.getId(), true, v1))
                .isInstanceOf(RetryablePipelineException.class);
        assertThat(store.releaseRunningJobToQueued(job.getId(), v1, "503")).isTrue();

        // Attempt 2: MQ redelivers -> Checkpoint 2 skips FFmpeg & ASR completely!
        Integer v2 = store.claimQueuedJobWithLease(
                job.getId(), JobStage.TRANSCODING, LocalDateTime.now(), LocalDateTime.now().plusMinutes(5));
        stageOneExecutor.executeTranscribeAndProofread(job.getId(), true, v2);

        verify(preprocessor, times(1)).normalizeToMono16kMp3(any());
        verify(asrClient, times(1)).submitTask(anyString());
        verify(llmClient, times(2)).proofreadTranscript(any());
        assertThat(store.findJobById(job.getId()).getStatus()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(store.findInterviewById(record.getId()).getAnalysisStatus())
                .isEqualTo(AnalysisStatus.READY_FOR_EXTRACT);
    }

    private InterviewRecord saveInterview(AnalysisStatus status, String originalKey) {
        InterviewRecord record = new InterviewRecord();
        record.setCompany("CheckpointCo");
        record.setPosition("Backend");
        record.setRoundName("一面");
        record.setAnalysisStatus(status);
        record.setOriginalAudioKey(originalKey);
        return store.saveInterview(record);
    }

    private AnalysisJob insertQueuedJob(Long interviewId, JobType type, JobStage stage) {
        AnalysisJob job = new AnalysisJob();
        job.setInterviewId(interviewId);
        job.setJobType(type);
        job.setStatus(JobStatus.QUEUED);
        job.setCurrentStage(stage);
        job.setMqSendStatus(MqSendStatus.SENT);
        job.setCreatedAt(LocalDateTime.now());
        store.insertJob(job);
        return job;
    }

    private TranscriptSegment rawSegment(Long interviewId, int seqId, String text) {
        TranscriptSegment seg = new TranscriptSegment();
        seg.setInterviewId(interviewId);
        seg.setSeqId(seqId);
        seg.setStartMs(0L);
        seg.setEndMs(1000L);
        seg.setRawSpeakerId("0");
        seg.setSpeakerId("0");
        seg.setRawText(text);
        seg.setEditedText(text);
        seg.setEditSource(EditSource.RAW);
        seg.setStatus(SegmentStatus.ACTIVE);
        return seg;
    }
}
