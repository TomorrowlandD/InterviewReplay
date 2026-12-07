package com.interviewreplay.pipeline;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.interviewreplay.common.AnalysisStatus;
import com.interviewreplay.common.JobStage;
import com.interviewreplay.common.JobStatus;
import com.interviewreplay.common.JobType;
import com.interviewreplay.common.MqSendStatus;
import com.interviewreplay.config.AnalysisMqProperties;
import com.interviewreplay.config.OssProperties;
import com.interviewreplay.entity.AnalysisJob;
import com.interviewreplay.entity.InterviewRecord;
import com.interviewreplay.integration.asr.AsrClient;
import com.interviewreplay.integration.asr.AsrSegment;
import com.interviewreplay.integration.asr.AsrTaskResult;
import com.interviewreplay.integration.asr.AsrTaskStatus;
import com.interviewreplay.integration.llm.LlmClient;
import com.interviewreplay.integration.llm.ProofreadResult;
import com.interviewreplay.integration.media.AudioPreprocessor;
import com.interviewreplay.integration.media.AudioProcessResult;
import com.interviewreplay.integration.storage.AudioStorageService;
import com.interviewreplay.integration.storage.PresignedUrlResult;
import java.io.IOException;
import java.net.SocketTimeoutException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.List;
import org.apache.rocketmq.client.consumer.DefaultMQPushConsumer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;

class StageOneMqConsumerTest {

    private InMemoryPipelineStore store;
    private AudioStorageService storageService;
    private AudioPreprocessor preprocessor;
    private AsrClient asrClient;
    private LlmClient llmClient;
    private StageOneExecutor executor;
    private AnalysisMqProperties mqProperties;
    private StageOneMqConsumer consumer;

    @BeforeEach
    void setUp() {
        store = new InMemoryPipelineStore();
        storageService = mock(AudioStorageService.class);
        preprocessor = mock(AudioPreprocessor.class);
        asrClient = mock(AsrClient.class);
        llmClient = mock(LlmClient.class);
        OssProperties ossProperties = new OssProperties();
        PlatformTransactionManager txManager = InMemoryPipelineStore.newTransactionManager();
        executor = new StageOneExecutor(
                store, storageService, preprocessor, asrClient, llmClient, ossProperties, txManager);
        executor.setAsrPollingConfig(0L, 5);

        mqProperties = new AnalysisMqProperties();
        mqProperties.setStage1ConsumeThreadMin(2);
        mqProperties.setStage1ConsumeThreadMax(4);
        mqProperties.setStage1ConsumeTimeoutMinutes(60L);
        mqProperties.setMaxReconsumeTimes(3);
        mqProperties.setStage1MaxReconsumeTimes(6);
        consumer = new StageOneMqConsumer(store, executor, mqProperties);
    }

    @Test
    void prepareStartAppliesTimeoutAndConcurrencySettings() {
        DefaultMQPushConsumer pushConsumer = mock(DefaultMQPushConsumer.class);
        consumer.prepareStart(pushConsumer);

        verify(pushConsumer).setConsumeThreadMin(2);
        verify(pushConsumer).setConsumeThreadMax(4);
        verify(pushConsumer).setConsumeTimeout(60L);
        verify(pushConsumer).setMaxReconsumeTimes(6);
    }

    @Test
    void claimsQueuedJobExecutesAndSucceeds() throws Exception {
        InterviewRecord record = saveInterview(AnalysisStatus.TRANSCODING, "audio/raw.mp3");
        AnalysisJob job = insertJob(record.getId(), JobType.TRANSCRIBE_AND_PROOFREAD, JobStatus.QUEUED);
        stubSuccessfulStageOne();

        consumer.onMessage(new AnalysisJobMessage(job.getId(), record.getId(), JobType.TRANSCRIBE_AND_PROOFREAD, false));

        assertThat(store.findJobById(job.getId()).getStatus()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(store.findInterviewById(record.getId()).getAnalysisStatus())
                .isEqualTo(AnalysisStatus.READY_FOR_EXTRACT);
    }

    @Test
    void skipsDuplicateOrTerminalDeliveryWithoutRunningExecutor() throws Exception {
        InterviewRecord record = saveInterview(AnalysisStatus.TRANSCODING, "audio/raw.mp3");
        AnalysisJob runningJob = insertJob(record.getId(), JobType.TRANSCRIBE_AND_PROOFREAD, JobStatus.RUNNING);
        AnalysisJob doneJob = insertJob(record.getId(), JobType.TRANSCRIBE_AND_PROOFREAD, JobStatus.SUCCEEDED);

        consumer.onMessage(new AnalysisJobMessage(runningJob.getId(), record.getId(), JobType.TRANSCRIBE_AND_PROOFREAD, false));
        consumer.onMessage(new AnalysisJobMessage(doneJob.getId(), record.getId(), JobType.TRANSCRIBE_AND_PROOFREAD, false));

        verify(storageService, never()).downloadToTempFile(anyString(), anyString());
        assertThat(store.findJobById(runningJob.getId()).getStatus()).isEqualTo(JobStatus.RUNNING);
        assertThat(store.findJobById(doneJob.getId()).getStatus()).isEqualTo(JobStatus.SUCCEEDED);
    }

    @Test
    void retryableErrorRollsBackToQueuedThenRecoversOnRetry() throws Exception {
        InterviewRecord record = saveInterview(AnalysisStatus.TRANSCODING, "audio/raw.mp3");
        AnalysisJob job = insertJob(record.getId(), JobType.TRANSCRIBE_AND_PROOFREAD, JobStatus.QUEUED);

        Path downloaded = Files.createTempFile("stage1-dl-", ".mp3");
        Path normalized = Files.createTempFile("stage1-norm-", ".mp3");
        Files.writeString(normalized, "audio");

        when(storageService.downloadToTempFile(anyString(), anyString()))
                .thenThrow(new RuntimeException("OSS download failed", new SocketTimeoutException("OSS read timed out")))
                .thenReturn(downloaded);
        when(preprocessor.normalizeToMono16kMp3(any())).thenReturn(new AudioProcessResult(normalized, 12000L, 16000, true));
        when(storageService.generatePresignedUrl(anyString(), any(Duration.class)))
                .thenReturn(new PresignedUrlResult("https://mock/audio.mp3", OffsetDateTime.now().plusHours(1)));
        when(asrClient.submitTask(anyString())).thenReturn("asr-task-1");
        when(asrClient.queryTask("asr-task-1")).thenReturn(new AsrTaskResult(
                AsrTaskStatus.SUCCEEDED,
                List.of(new AsrSegment(1, "0", 0L, 1000L, "你好")), null));
        when(llmClient.proofreadTranscript(any())).thenReturn(new ProofreadResult(List.of(), 10, 5));

        AnalysisJobMessage msg = new AnalysisJobMessage(job.getId(), record.getId(), JobType.TRANSCRIBE_AND_PROOFREAD, false);

        // First attempt throws RetryablePipelineException and MUST roll back job status to QUEUED.
        assertThatThrownBy(() -> consumer.onMessage(msg))
                .isInstanceOf(RetryablePipelineException.class);
        assertThat(store.findJobById(job.getId()).getStatus()).isEqualTo(JobStatus.QUEUED);

        // Second attempt re-claims QUEUED -> RUNNING and succeeds.
        consumer.onMessage(msg);
        assertThat(store.findJobById(job.getId()).getStatus()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(store.findInterviewById(record.getId()).getAnalysisStatus())
                .isEqualTo(AnalysisStatus.READY_FOR_EXTRACT);
    }

    @Test
    void nonRetryableErrorMarksFailedAndAcksWithoutThrowing() {
        InterviewRecord record = saveInterview(AnalysisStatus.TRANSCODING, "");
        AnalysisJob job = insertJob(record.getId(), JobType.TRANSCRIBE_AND_PROOFREAD, JobStatus.QUEUED);

        consumer.onMessage(new AnalysisJobMessage(job.getId(), record.getId(), JobType.TRANSCRIBE_AND_PROOFREAD, false));

        assertThat(store.findJobById(job.getId()).getStatus()).isEqualTo(JobStatus.FAILED);
        assertThat(store.findInterviewById(record.getId()).getAnalysisStatus())
                .isEqualTo(AnalysisStatus.TRANSCRIBE_FAILED);
    }

    private void stubSuccessfulStageOne() throws IOException {
        Path downloaded = Files.createTempFile("stage1-ok-dl-", ".mp3");
        Path normalized = Files.createTempFile("stage1-ok-norm-", ".mp3");
        Files.writeString(normalized, "audio");
        when(storageService.downloadToTempFile(anyString(), anyString())).thenReturn(downloaded);
        when(preprocessor.normalizeToMono16kMp3(any())).thenReturn(new AudioProcessResult(normalized, 15000L, 16000, true));
        when(storageService.generatePresignedUrl(anyString(), any(Duration.class)))
                .thenReturn(new PresignedUrlResult("https://mock/audio.mp3", OffsetDateTime.now().plusHours(1)));
        when(asrClient.submitTask(anyString())).thenReturn("asr-task-ok");
        when(asrClient.queryTask("asr-task-ok")).thenReturn(new AsrTaskResult(
                AsrTaskStatus.SUCCEEDED,
                List.of(new AsrSegment(1, "0", 0L, 1000L, "请做一下自我介绍")), null));
        when(llmClient.proofreadTranscript(any())).thenReturn(new ProofreadResult(List.of(), 20, 10));
    }

    private InterviewRecord saveInterview(AnalysisStatus status, String audioKey) {
        InterviewRecord record = new InterviewRecord();
        record.setCompany("Stage1Co");
        record.setPosition("Java");
        record.setRoundName("一面");
        record.setAnalysisStatus(status);
        record.setOriginalAudioKey(audioKey);
        return store.saveInterview(record);
    }

    private AnalysisJob insertJob(Long interviewId, JobType type, JobStatus status) {
        AnalysisJob job = new AnalysisJob();
        job.setInterviewId(interviewId);
        job.setJobType(type);
        job.setStatus(status);
        job.setCurrentStage(JobStage.TRANSCODING);
        job.setMqSendStatus(MqSendStatus.SENT);
        job.setCreatedAt(LocalDateTime.now());
        store.insertJob(job);
        return job;
    }
}
