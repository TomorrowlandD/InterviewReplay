package com.interviewreplay.pipeline;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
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
import com.interviewreplay.config.AnalysisMqProperties;
import com.interviewreplay.entity.AnalysisJob;
import com.interviewreplay.entity.InterviewRecord;
import com.interviewreplay.entity.TranscriptSegment;
import com.interviewreplay.integration.llm.ExtractedQa;
import com.interviewreplay.integration.llm.LlmClient;
import com.interviewreplay.integration.llm.QaExtractResult;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.web.client.ResourceAccessException;

class StageTwoMqConsumerTest {

    private InMemoryPipelineStore store;
    private LlmClient llmClient;
    private StageTwoExecutor executor;
    private StageTwoMqConsumer consumer;

    @BeforeEach
    void setUp() {
        store = new InMemoryPipelineStore();
        llmClient = mock(LlmClient.class);
        PlatformTransactionManager txManager = InMemoryPipelineStore.newTransactionManager();
        executor = new StageTwoExecutor(store, llmClient, txManager);
        consumer = new StageTwoMqConsumer(store, executor, new AnalysisMqProperties());
    }

    @Test
    void claimsQueuedJobAndExtractsQasSuccessfully() {
        InterviewRecord record = saveInterviewWithTranscript(AnalysisStatus.EXTRACTING);
        AnalysisJob job = insertJob(record.getId(), JobStatus.QUEUED);
        when(llmClient.extractQaList(any())).thenReturn(new QaExtractResult(
                List.of(new ExtractedQa(QaCategory.FUNDAMENTALS, "HashMap 扩容机制？", "2 倍扩容", 1, 1)),
                100, 50, "stop"));

        consumer.onMessage(new AnalysisJobMessage(job.getId(), record.getId(), JobType.EXTRACT_QA, false));

        assertThat(store.findJobById(job.getId()).getStatus()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(store.findInterviewById(record.getId()).getAnalysisStatus()).isEqualTo(AnalysisStatus.COMPLETED);
        assertThat(store.listQas(record.getId())).hasSize(1);
    }

    @Test
    void skipsDuplicateDeliveryWhenJobAlreadyRunning() {
        InterviewRecord record = saveInterviewWithTranscript(AnalysisStatus.EXTRACTING);
        AnalysisJob job = insertJob(record.getId(), JobStatus.RUNNING);

        consumer.onMessage(new AnalysisJobMessage(job.getId(), record.getId(), JobType.EXTRACT_QA, false));

        verify(llmClient, never()).extractQaList(any());
        assertThat(store.findJobById(job.getId()).getStatus()).isEqualTo(JobStatus.RUNNING);
    }

    @Test
    void retryableLlmErrorRollsBackToQueuedThenRecovers() {
        InterviewRecord record = saveInterviewWithTranscript(AnalysisStatus.EXTRACTING);
        AnalysisJob job = insertJob(record.getId(), JobStatus.QUEUED);
        when(llmClient.extractQaList(any()))
                .thenThrow(new ResourceAccessException("503 Service Temporarily Unavailable"))
                .thenReturn(new QaExtractResult(
                        List.of(new ExtractedQa(QaCategory.PROJECT, "RocketMQ 如何保证可靠投递？", "本地消息表+补发", 1, 1)),
                        80, 40, "stop"));

        AnalysisJobMessage msg = new AnalysisJobMessage(job.getId(), record.getId(), JobType.EXTRACT_QA, false);

        assertThatThrownBy(() -> consumer.onMessage(msg))
                .isInstanceOf(RetryablePipelineException.class);
        assertThat(store.findJobById(job.getId()).getStatus()).isEqualTo(JobStatus.QUEUED);

        consumer.onMessage(msg);
        assertThat(store.findJobById(job.getId()).getStatus()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(store.findInterviewById(record.getId()).getAnalysisStatus()).isEqualTo(AnalysisStatus.COMPLETED);
    }

    @Test
    void nonRetryableAnchorErrorMarksFailedAndAcks() {
        InterviewRecord record = saveInterviewWithTranscript(AnalysisStatus.EXTRACTING);
        AnalysisJob job = insertJob(record.getId(), JobStatus.QUEUED);
        when(llmClient.extractQaList(any())).thenReturn(new QaExtractResult(
                List.of(new ExtractedQa(QaCategory.OTHER, "无效锚点题", "答", 99, 100)),
                50, 20, "stop"));

        consumer.onMessage(new AnalysisJobMessage(job.getId(), record.getId(), JobType.EXTRACT_QA, false));

        assertThat(store.findJobById(job.getId()).getStatus()).isEqualTo(JobStatus.FAILED);
        assertThat(store.findInterviewById(record.getId()).getAnalysisStatus()).isEqualTo(AnalysisStatus.EXTRACT_FAILED);
    }

    private InterviewRecord saveInterviewWithTranscript(AnalysisStatus status) {
        InterviewRecord record = new InterviewRecord();
        record.setCompany("Stage2Co");
        record.setPosition("Java");
        record.setRoundName("二面");
        record.setAnalysisStatus(status);
        record.setTranscriptVersion(1);
        store.saveInterview(record);

        TranscriptSegment seg = new TranscriptSegment();
        seg.setInterviewId(record.getId());
        seg.setSeqId(1);
        seg.setStartMs(0L);
        seg.setEndMs(3000L);
        seg.setRawSpeakerId("0");
        seg.setSpeakerId("0");
        seg.setRawText("讲一下 HashMap");
        seg.setEditedText("讲一下 HashMap");
        seg.setEditSource(EditSource.RAW);
        seg.setStatus(SegmentStatus.ACTIVE);
        store.seedSegments(record.getId(), List.of(seg));
        return record;
    }

    private AnalysisJob insertJob(Long interviewId, JobStatus status) {
        AnalysisJob job = new AnalysisJob();
        job.setInterviewId(interviewId);
        job.setJobType(JobType.EXTRACT_QA);
        job.setStatus(status);
        job.setCurrentStage(JobStage.EXTRACTING);
        job.setInputTranscriptVersion(1);
        job.setMqSendStatus(MqSendStatus.SENT);
        job.setCreatedAt(LocalDateTime.now());
        store.insertJob(job);
        return job;
    }
}
