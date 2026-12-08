package com.interviewreplay.pipeline;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.interviewreplay.common.AnalysisStatus;
import com.interviewreplay.common.BusinessException;
import com.interviewreplay.common.EditSource;
import com.interviewreplay.common.ErrorCode;
import com.interviewreplay.common.JobStage;
import com.interviewreplay.common.JobStatus;
import com.interviewreplay.common.JobType;
import com.interviewreplay.common.MasteryStatus;
import com.interviewreplay.common.QaCategory;
import com.interviewreplay.common.QaSource;
import com.interviewreplay.config.OssProperties;
import com.interviewreplay.entity.AnalysisJob;
import com.interviewreplay.entity.InterviewQa;
import com.interviewreplay.entity.InterviewRecord;
import com.interviewreplay.entity.TranscriptSegment;
import com.interviewreplay.entity.dto.AnalysisStatusView;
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
import com.interviewreplay.service.AnalysisPipelineService;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;

class AnalysisPipelineRegressionTest {

    private InMemoryPipelineStore store;
    private PlatformTransactionManager txManager;
    private AudioStorageService storageService;
    private AudioPreprocessor audioPreprocessor;
    private AsrClient asrClient;
    private LlmClient llmClient;
    private OssProperties ossProperties;
    private StageOneExecutor stageOneExecutor;
    private StageTwoExecutor stageTwoExecutor;
    private ThreadPoolAnalysisDispatcher dispatcher;
    private AnalysisRecoveryRunner recoveryRunner;
    private AnalysisPipelineService pipelineService;

    @BeforeEach
    void setUp() {
        store = new InMemoryPipelineStore();
        txManager = InMemoryPipelineStore.newTransactionManager();
        storageService = mock(AudioStorageService.class);
        audioPreprocessor = mock(AudioPreprocessor.class);
        asrClient = mock(AsrClient.class);
        llmClient = mock(LlmClient.class);
        ossProperties = new OssProperties();
        ossProperties.setSignedUrlTtl(Duration.ofMinutes(30));

        stageOneExecutor = new StageOneExecutor(
                store, storageService, audioPreprocessor, asrClient, llmClient, ossProperties, txManager);
        stageOneExecutor.setAsrPollingConfig(0L, 5);

        stageTwoExecutor = new StageTwoExecutor(store, llmClient, txManager);

        // Synchronous executor executes afterCommit tasks deterministically on the test thread.
        Executor directExecutor = Runnable::run;
        dispatcher = new ThreadPoolAnalysisDispatcher(
                store, directExecutor, stageOneExecutor, stageTwoExecutor, txManager);
        recoveryRunner = new AnalysisRecoveryRunner(store, dispatcher, txManager);
        pipelineService = new AnalysisPipelineService(store, dispatcher, txManager);
    }

    /**
     * Core regression #1:
     * Re-extraction failure preserves existing QAs and user notes;
     * confirmed retry succeeds and atomically replaces QAs with seq_id -> ms timestamps.
     */
    @Test
    void reExtractFailurePreservesExistingQasAndNotes() {
        InterviewRecord record = newInterview(AnalysisStatus.COMPLETED);
        record.setTranscriptVersion(2);
        record.setQaSourceVersion(1);
        record.setQaManuallyModified(true);
        record.setQaCount(1);
        store.saveInterview(record);
        store.seedSegments(record.getId(), sampleSegments(record.getId()));

        InterviewQa existingQa = new InterviewQa();
        existingQa.setSortOrder(1);
        existingQa.setCategory(QaCategory.PROJECT);
        existingQa.setQuestion("旧问题：Redis 缓存击穿怎么解决？");
        existingQa.setAnswerSummary("旧回答要点");
        existingQa.setUserNotes("我的重要复盘笔记，绝对不能丢！");
        existingQa.setIsStarred(true);
        existingQa.setMasteryStatus(MasteryStatus.ORGANIZED);
        existingQa.setSource(QaSource.MANUAL);
        store.seedQas(record.getId(), List.of(existingQa));

        // 1. Without confirmedOverwrite, must reject with 40902.
        assertThatThrownBy(() -> dispatcher.dispatchExtractQa(record.getId(), false))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).getErrorCode())
                .isEqualTo(ErrorCode.OVERWRITE_CONFIRMATION_REQUIRED);

        // 2. Confirmed re-extract where LLM times out / fails.
        AtomicBoolean oldQaReadableDuringExtracting = new AtomicBoolean(false);
        when(llmClient.extractQaList(anyList())).thenAnswer(inv -> {
            // While EXTRACTING, old QAs and user notes must still be intact and readable.
            List<InterviewQa> inFlightQas = store.listQas(record.getId());
            oldQaReadableDuringExtracting.set(
                    inFlightQas.size() == 1
                            && "我的重要复盘笔记，绝对不能丢！".equals(inFlightQas.get(0).getUserNotes())
                            && store.findInterviewById(record.getId()).getAnalysisStatus() == AnalysisStatus.EXTRACTING);
            throw new RuntimeException("DeepSeek read timeout");
        });

        Long failedJobId = dispatcher.dispatchExtractQa(record.getId(), true);

        assertThat(oldQaReadableDuringExtracting.get()).isTrue();
        assertThat(store.findJobById(failedJobId).getStatus()).isEqualTo(JobStatus.FAILED);
        assertThat(store.findInterviewById(record.getId()).getAnalysisStatus())
                .isEqualTo(AnalysisStatus.EXTRACT_FAILED);
        assertThat(store.findInterviewById(record.getId()).getQaManuallyModified()).isTrue();
        assertThat(store.findInterviewById(record.getId()).getQaCount()).isEqualTo(1);
        List<InterviewQa> preservedQas = store.listQas(record.getId());
        assertThat(preservedQas).hasSize(1);
        assertThat(preservedQas.get(0).getUserNotes()).isEqualTo("我的重要复盘笔记，绝对不能丢！");
        assertThat(preservedQas.get(0).getIsStarred()).isTrue();

        // 3. Invalid seq_id anchor also fails cleanly without touching old QAs.
        org.mockito.Mockito.doReturn(new QaExtractResult(
                List.of(new ExtractedQa(QaCategory.FUNDAMENTALS, "非法锚点题", "summary", 1, 999)),
                100, 50, "stop")).when(llmClient).extractQaList(anyList());
        Long invalidAnchorJobId = dispatcher.dispatchRetry(record.getId());
        assertThat(store.findJobById(invalidAnchorJobId).getStatus()).isEqualTo(JobStatus.FAILED);
        assertThat(store.listQas(record.getId())).hasSize(1);
        assertThat(store.listQas(record.getId()).get(0).getUserNotes()).isEqualTo("我的重要复盘笔记，绝对不能丢！");

        // 4. Valid retry atomically replaces QAs and backfills timestamps from seq_id anchors.
        org.mockito.Mockito.doReturn(new QaExtractResult(
                List.of(new ExtractedQa(QaCategory.FUNDAMENTALS, "谈谈 JVM 垃圾回收", "分代收集与 G1", 1, 2)),
                320, 120, "stop")).when(llmClient).extractQaList(anyList());
        Long successJobId = dispatcher.dispatchRetry(record.getId());

        assertThat(store.findJobById(successJobId).getStatus()).isEqualTo(JobStatus.SUCCEEDED);
        InterviewRecord updated = store.findInterviewById(record.getId());
        assertThat(updated.getAnalysisStatus()).isEqualTo(AnalysisStatus.COMPLETED);
        assertThat(updated.getQaCount()).isEqualTo(1);
        assertThat(updated.getQaSourceVersion()).isEqualTo(2);
        assertThat(updated.getQaManuallyModified()).isFalse();

        List<InterviewQa> replaced = store.listQas(record.getId());
        assertThat(replaced).hasSize(1);
        assertThat(replaced.get(0).getQuestion()).isEqualTo("谈谈 JVM 垃圾回收");
        assertThat(replaced.get(0).getStartMs()).isEqualTo(1000L);
        assertThat(replaced.get(0).getEndMs()).isEqualTo(8500L);
        assertThat(replaced.get(0).getSource()).isEqualTo(QaSource.AI);
    }

    /**
     * Core regression #2:
     * Startup recovery resumes TRANSCRIBING jobs with external_task_id (without re-submitting ASR),
     * marks deleted interviews' jobs CANCELLED, and transitions other interrupted jobs to retryable
     * failed states so retry works instead of getting stuck with 409.
     */
    @Test
    void startupRecoveryResumesAsrAndUnblocksInterruptedJobs() {
        // Case A: TRANSCRIBING with persisted external_task_id -> resumes polling directly.
        InterviewRecord transcribingInterview = newInterview(AnalysisStatus.TRANSCRIBING);
        transcribingInterview.setNormalizedAudioKey("interviews/1/normalized/norm.mp3");
        store.saveInterview(transcribingInterview);

        AnalysisJob asrJob = new AnalysisJob();
        asrJob.setInterviewId(transcribingInterview.getId());
        asrJob.setJobType(JobType.TRANSCRIBE_AND_PROOFREAD);
        asrJob.setStatus(JobStatus.RUNNING);
        asrJob.setCurrentStage(JobStage.TRANSCRIBING);
        asrJob.setExternalTaskId("dashscope-task-xyz");
        store.insertJob(asrJob);

        when(asrClient.queryTask("dashscope-task-xyz"))
                .thenReturn(new AsrTaskResult(AsrTaskStatus.RUNNING, null, null))
                .thenReturn(new AsrTaskResult(AsrTaskStatus.SUCCEEDED, List.of(
                        new AsrSegment(1, "0", 1000L, 4000L, "请介绍一下 JVM"),
                        new AsrSegment(2, "1", 4100L, 8500L, "JVM 分为堆和方法区")), null));
        when(llmClient.proofreadTranscript(anyList()))
                .thenReturn(new ProofreadResult(List.of(), 50, 10));

        // Case B: EXTRACTING interrupted by process crash -> becomes EXTRACT_FAILED (retryable, no 409).
        InterviewRecord extractingInterview = newInterview(AnalysisStatus.EXTRACTING);
        extractingInterview.setTranscriptVersion(1);
        store.saveInterview(extractingInterview);
        store.seedSegments(extractingInterview.getId(), sampleSegments(extractingInterview.getId()));

        AnalysisJob interruptedExtractJob = new AnalysisJob();
        interruptedExtractJob.setInterviewId(extractingInterview.getId());
        interruptedExtractJob.setJobType(JobType.EXTRACT_QA);
        interruptedExtractJob.setStatus(JobStatus.RUNNING);
        interruptedExtractJob.setCurrentStage(JobStage.EXTRACTING);
        interruptedExtractJob.setInputTranscriptVersion(1);
        store.insertJob(interruptedExtractJob);

        // Case C: Deleted interview with QUEUED job -> becomes CANCELLED.
        InterviewRecord deletedInterview = newInterview(AnalysisStatus.TRANSCODING);
        deletedInterview.setDeleted(true);
        store.saveInterview(deletedInterview);

        AnalysisJob orphanJob = new AnalysisJob();
        orphanJob.setInterviewId(deletedInterview.getId());
        orphanJob.setJobType(JobType.TRANSCRIBE_AND_PROOFREAD);
        orphanJob.setStatus(JobStatus.QUEUED);
        orphanJob.setCurrentStage(JobStage.TRANSCODING);
        store.insertJob(orphanJob);

        // Run startup recovery.
        recoveryRunner.recoverIncompleteJobs();

        // Verify Case A: ASR resumed without re-submitting, finished proofreading -> READY_FOR_EXTRACT.
        verify(asrClient, never()).submitTask(anyString());
        verify(asrClient, times(2)).queryTask("dashscope-task-xyz");
        assertThat(store.findJobById(asrJob.getId()).getStatus()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(store.findInterviewById(transcribingInterview.getId()).getAnalysisStatus())
                .isEqualTo(AnalysisStatus.READY_FOR_EXTRACT);
        assertThat(store.findInterviewById(transcribingInterview.getId()).getTranscriptVersion()).isEqualTo(1);

        // Verify Case B: Marked FAILED with restart message, and retry succeeds without 409!
        assertThat(store.findJobById(interruptedExtractJob.getId()).getStatus()).isEqualTo(JobStatus.FAILED);
        assertThat(store.findJobById(interruptedExtractJob.getId()).getErrorMessage())
                .isEqualTo(AnalysisRecoveryRunner.RESTART_INTERRUPTED_MESSAGE);
        assertThat(store.findInterviewById(extractingInterview.getId()).getAnalysisStatus())
                .isEqualTo(AnalysisStatus.EXTRACT_FAILED);

        when(llmClient.extractQaList(anyList())).thenReturn(new QaExtractResult(
                List.of(new ExtractedQa(QaCategory.FUNDAMENTALS, "JVM 内存模型", "堆、栈、元空间", 1, 2)),
                100, 40, "stop"));
        Long retriedJobId = dispatcher.dispatchRetry(extractingInterview.getId());
        assertThat(store.findJobById(retriedJobId).getStatus()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(store.findInterviewById(extractingInterview.getId()).getAnalysisStatus())
                .isEqualTo(AnalysisStatus.COMPLETED);

        // Verify Case C: Deleted interview's job marked CANCELLED.
        assertThat(store.findJobById(orphanJob.getId()).getStatus()).isEqualTo(JobStatus.CANCELLED);
    }

    /**
     * Core regression #3:
     * Concurrent transcript edit during EXTRACTING increments transcript_version while
     * job writes back its snapshotted input_transcript_version, so transcriptStale == true.
     */
    @Test
    void concurrentTranscriptEditDuringExtractionMarksTranscriptStale() {
        InterviewRecord record = newInterview(AnalysisStatus.READY_FOR_EXTRACT);
        record.setTranscriptVersion(1);
        store.saveInterview(record);
        store.seedSegments(record.getId(), sampleSegments(record.getId()));

        when(llmClient.extractQaList(anyList())).thenAnswer(inv -> {
            // Simulate user saving a transcript edit concurrently while LLM is extracting.
            store.incrementTranscriptVersion(record.getId());
            return new QaExtractResult(
                    List.of(new ExtractedQa(QaCategory.PROJECT, "并发场景设计", "使用乐观锁和版本号", 1, 2)),
                    200, 80, "stop");
        });

        Long jobId = dispatcher.dispatchExtractQa(record.getId(), false);

        assertThat(store.findJobById(jobId).getInputTranscriptVersion()).isEqualTo(1);
        AnalysisStatusView statusView = pipelineService.getAnalysisStatus(record.getId());
        assertThat(statusView.analysisStatus()).isEqualTo(AnalysisStatus.COMPLETED);
        assertThat(statusView.transcriptVersion()).isEqualTo(2);
        assertThat(statusView.qaSourceVersion()).isEqualTo(1);
        assertThat(statusView.transcriptStale()).isTrue();
    }

    /**
     * Core regression #4:
     * Deleting an interview while Stage 1 or Stage 2 is in flight blocks all DB write-backs
     * and marks the in-flight job CANCELLED.
     */
    @Test
    void deletingInterviewDuringInFlightJobBlocksWriteBack() {
        // Part A: Delete during Stage 1 ASR polling.
        InterviewRecord stage1Record = newInterview(AnalysisStatus.PENDING);
        stage1Record.setOriginalAudioKey("interviews/10/original/raw.mp3");
        stage1Record.setNormalizedAudioKey("interviews/10/normalized/norm.mp3");
        store.saveInterview(stage1Record);

        when(storageService.doesObjectExist("interviews/10/normalized/norm.mp3")).thenReturn(true);
        when(storageService.generatePresignedUrl(eq("interviews/10/normalized/norm.mp3"), any()))
                .thenReturn(new PresignedUrlResult("https://oss.example/signed", OffsetDateTime.now().plusMinutes(30)));
        when(asrClient.submitTask("https://oss.example/signed")).thenReturn("task-del-1");
        when(asrClient.queryTask("task-del-1")).thenAnswer(inv -> {
            // Simulate DELETE /interviews/{id} arriving while ASR finishes.
            store.markInterviewDeleted(stage1Record.getId());
            return new AsrTaskResult(AsrTaskStatus.SUCCEEDED, List.of(
                    new AsrSegment(1, "0", 0L, 3000L, "不该落库的句子")), null);
        });

        Long stage1JobId = dispatcher.dispatchTranscribeAndProofread(stage1Record.getId());
        assertThat(store.findJobById(stage1JobId).getStatus()).isEqualTo(JobStatus.CANCELLED);
        assertThat(store.listTranscriptSegments(stage1Record.getId())).isEmpty();

        // Part B: Delete during Stage 2 LLM extraction.
        InterviewRecord stage2Record = newInterview(AnalysisStatus.READY_FOR_EXTRACT);
        stage2Record.setTranscriptVersion(1);
        store.saveInterview(stage2Record);
        store.seedSegments(stage2Record.getId(), sampleSegments(stage2Record.getId()));

        when(llmClient.extractQaList(anyList())).thenAnswer(inv -> {
            store.markInterviewDeleted(stage2Record.getId());
            return new QaExtractResult(
                    List.of(new ExtractedQa(QaCategory.OTHER, "不该落库的问答", "summary", 1, 2)),
                    100, 40, "stop");
        });

        Long stage2JobId = dispatcher.dispatchExtractQa(stage2Record.getId(), false);
        assertThat(store.findJobById(stage2JobId).getStatus()).isEqualTo(JobStatus.CANCELLED);
        assertThat(store.listQas(stage2Record.getId())).isEmpty();
        assertThat(store.findInterviewById(stage2Record.getId()).getAnalysisStatus())
                .isNotEqualTo(AnalysisStatus.COMPLETED);
    }

    /**
     * Invariant check: AI incremental proofreading never overwrites MANUAL segments.
     */
    @Test
    void aiProofreadSkipsManualSegments() {
        InterviewRecord record = newInterview(AnalysisStatus.PROOFREAD_FAILED);
        record.setTranscriptVersion(2);
        store.saveInterview(record);

        TranscriptSegment rawSeg = new TranscriptSegment();
        rawSeg.setSeqId(1);
        rawSeg.setStartMs(1000L);
        rawSeg.setEndMs(3000L);
        rawSeg.setRawSpeakerId("0");
        rawSeg.setSpeakerId("0");
        rawSeg.setRawText("介绍一下瑞迪斯");
        rawSeg.setEditedText("介绍一下瑞迪斯");
        rawSeg.setEditSource(EditSource.RAW);

        TranscriptSegment manualSeg = new TranscriptSegment();
        manualSeg.setSeqId(2);
        manualSeg.setStartMs(3100L);
        manualSeg.setEndMs(6000L);
        manualSeg.setRawSpeakerId("0");
        manualSeg.setSpeakerId("1");
        manualSeg.setRawText("原始文本");
        manualSeg.setEditedText("人工精修后的文本");
        manualSeg.setEditSource(EditSource.MANUAL);

        store.seedSegments(record.getId(), List.of(rawSeg, manualSeg));

        when(llmClient.proofreadTranscript(anyList())).thenReturn(new ProofreadResult(
                List.of(
                        new TranscriptPatch(1, null, "介绍一下 Redis"),
                        new TranscriptPatch(2, "0", "AI 企图覆盖人工修订")),
                120, 30));

        Long jobId = dispatcher.dispatchProofreadOnly(record.getId());

        assertThat(store.findJobById(jobId).getStatus()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(store.findInterviewById(record.getId()).getAnalysisStatus())
                .isEqualTo(AnalysisStatus.READY_FOR_EXTRACT);

        List<TranscriptSegment> segments = store.listTranscriptSegments(record.getId());
        assertThat(segments.get(0).getEditedText()).isEqualTo("介绍一下 Redis");
        assertThat(segments.get(0).getEditSource()).isEqualTo(EditSource.AI);
        assertThat(segments.get(1).getEditedText()).isEqualTo("人工精修后的文本");
        assertThat(segments.get(1).getSpeakerId()).isEqualTo("1");
        assertThat(segments.get(1).getEditSource()).isEqualTo(EditSource.MANUAL);
    }

    /**
     * Invariant check: Executor rejection immediately marks job FAILED and rolls back interview
     * to retryable failed state.
     */
    @Test
    void executorRejectionMarksJobFailedAndAllowsRetry() {
        Executor rejectingExecutor = cmd -> {
            throw new RejectedExecutionException("queue full");
        };
        ThreadPoolAnalysisDispatcher rejectingDispatcher = new ThreadPoolAnalysisDispatcher(
                store, rejectingExecutor, stageOneExecutor, stageTwoExecutor, txManager);

        InterviewRecord record = newInterview(AnalysisStatus.PENDING);
        record.setOriginalAudioKey("interviews/99/original/a.mp3");
        store.saveInterview(record);

        Long jobId = rejectingDispatcher.dispatchTranscribeAndProofread(record.getId());

        assertThat(store.findJobById(jobId).getStatus()).isEqualTo(JobStatus.FAILED);
        assertThat(store.findInterviewById(record.getId()).getAnalysisStatus())
                .isEqualTo(AnalysisStatus.TRANSCRIBE_FAILED);
    }

    /**
     * Invariant check: Temp files created during download & transcoding are always cleaned up.
     */
    @Test
    void transcodeCleansUpTempFilesInFinally() throws IOException {
        Path downloaded = Files.createTempFile("ir-dl-", ".wav");
        Path transcoded = Files.createTempFile("ir-out-", ".mp3");
        Files.writeString(downloaded, "raw");
        Files.writeString(transcoded, "mp3");

        InterviewRecord record = newInterview(AnalysisStatus.PENDING);
        record.setOriginalAudioKey("interviews/5/original/raw.wav");
        store.saveInterview(record);

        when(storageService.downloadToTempFile("interviews/5/original/raw.wav", ".wav")).thenReturn(downloaded);
        when(audioPreprocessor.normalizeToMono16kMp3(downloaded))
                .thenReturn(new AudioProcessResult(transcoded, 120_000L, 2, true));
        when(storageService.generatePresignedUrl(anyString(), any()))
                .thenReturn(new PresignedUrlResult("https://oss.example/norm", OffsetDateTime.now().plusMinutes(30)));
        when(asrClient.submitTask("https://oss.example/norm")).thenReturn("task-temp-1");
        when(asrClient.queryTask("task-temp-1")).thenReturn(new AsrTaskResult(
                AsrTaskStatus.SUCCEEDED,
                List.of(new AsrSegment(1, "0", 0L, 2000L, "你好")),
                null));
        when(llmClient.proofreadTranscript(anyList())).thenReturn(new ProofreadResult(List.of(), 10, 5));

        Long jobId = dispatcher.dispatchTranscribeAndProofread(record.getId());

        assertThat(store.findJobById(jobId).getStatus()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(Files.exists(downloaded)).isFalse();
        assertThat(Files.exists(transcoded)).isFalse();
        verify(storageService).upload(anyString(), any(), anyLong(), eq("audio/mpeg"));
    }

    /**
     * Regression for HikariCP connection-pool starvation deadlock under burst rejection:
     * Executor submission (and rejection fallback) must run AFTER the dispatch transaction
     * has fully completed and released its JDBC connection (not inside afterCommit()).
     */
    @Test
    void rejectedExecutionRunsAfterTransactionCompletionWithoutNestedConnectionHold() {
        InterviewRecord record = newInterview(AnalysisStatus.READY_FOR_EXTRACT);
        record.setTranscriptVersion(1);
        store.saveInterview(record);
        store.seedSegments(record.getId(), sampleSegments(record.getId()));

        AtomicBoolean txActiveDuringSubmit = new AtomicBoolean(true);
        AtomicBoolean syncActiveDuringSubmit = new AtomicBoolean(true);
        Executor rejectingExecutor = task -> {
            txActiveDuringSubmit.set(
                    org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive());
            syncActiveDuringSubmit.set(
                    org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive());
            throw new RejectedExecutionException("queue full");
        };

        ThreadPoolAnalysisDispatcher rejectingDispatcher = new ThreadPoolAnalysisDispatcher(
                store, rejectingExecutor, stageOneExecutor, stageTwoExecutor, txManager);

        Long jobId = rejectingDispatcher.dispatchExtractQa(record.getId(), true);

        assertThat(txActiveDuringSubmit.get()).isFalse();
        assertThat(syncActiveDuringSubmit.get()).isFalse();
        assertThat(store.findJobById(jobId).getStatus()).isEqualTo(JobStatus.FAILED);
        assertThat(store.findInterviewById(record.getId()).getAnalysisStatus())
                .isEqualTo(AnalysisStatus.EXTRACT_FAILED);
    }

    private static InterviewRecord newInterview(AnalysisStatus status) {
        InterviewRecord record = new InterviewRecord();
        record.setUserId(1L);
        record.setCompany("TestCorp");
        record.setPosition("Backend Engineer");
        record.setRoundName("一面");
        record.setInterviewTime(LocalDateTime.now());
        record.setAnalysisStatus(status);
        record.setDeleted(false);
        return record;
    }

    private static List<TranscriptSegment> sampleSegments(Long interviewId) {
        TranscriptSegment s1 = new TranscriptSegment();
        s1.setInterviewId(interviewId);
        s1.setSeqId(1);
        s1.setStartMs(1000L);
        s1.setEndMs(4000L);
        s1.setRawSpeakerId("0");
        s1.setSpeakerId("0");
        s1.setRawText("请介绍一下 JVM");
        s1.setEditedText("请介绍一下 JVM");
        s1.setEditSource(EditSource.RAW);

        TranscriptSegment s2 = new TranscriptSegment();
        s2.setInterviewId(interviewId);
        s2.setSeqId(2);
        s2.setStartMs(4100L);
        s2.setEndMs(8500L);
        s2.setRawSpeakerId("1");
        s2.setSpeakerId("1");
        s2.setRawText("JVM 包含堆和方法区");
        s2.setEditedText("JVM 包含堆和方法区");
        s2.setEditSource(EditSource.RAW);
        return List.of(s1, s2);
    }
}
