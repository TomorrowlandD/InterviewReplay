package com.interviewreplay.pipeline;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.interviewreplay.common.AnalysisStatus;
import com.interviewreplay.common.InterviewType;
import com.interviewreplay.common.JobStage;
import com.interviewreplay.common.JobStatus;
import com.interviewreplay.common.JobType;
import com.interviewreplay.common.MqSendStatus;
import com.interviewreplay.common.SegmentStatus;
import com.interviewreplay.common.SummaryStatus;
import com.interviewreplay.config.AnalysisMqProperties;
import com.interviewreplay.config.AnalysisRecoveryProperties;
import com.interviewreplay.entity.AnalysisJob;
import com.interviewreplay.entity.InterviewRecord;
import com.interviewreplay.entity.InterviewSummary;
import com.interviewreplay.entity.TranscriptSegment;
import com.interviewreplay.entity.dto.SummaryContent;
import com.interviewreplay.integration.llm.LlmClient;
import com.interviewreplay.integration.llm.SummaryGenerateResult;
import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.RejectedExecutionException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;

class SummaryExecutorAndIsolationTest {

    private InMemoryPipelineStore store;
    private PlatformTransactionManager txManager;
    private LlmClient llmClient;
    private SummaryExecutor executor;

    @BeforeEach
    void setUp() {
        store = new InMemoryPipelineStore();
        txManager = InMemoryPipelineStore.newTransactionManager();
        llmClient = mock(LlmClient.class);
        executor = new SummaryExecutor(store, llmClient, txManager);
    }

    @Test
    void executesSuccessfullyInParallelWithExtractingQaAndBackfillsMergedEndMs() {
        InterviewRecord record = seedInterview(AnalysisStatus.EXTRACTING, 2);
        seedSegments(record.getId());
        AnalysisJob job = seedSummaryJob(record.getId(), 2, null);

        when(llmClient.generateSummary(any(), any(), any())).thenReturn(new SummaryGenerateResult(
                "整场总结",
                List.of(
                        new SummaryGenerateResult.RawChapter("第二阶段", "技术深挖", 3, 4),
                        new SummaryGenerateResult.RawChapter("第一阶段", "自我介绍", 1, 2)),
                List.of(new SummaryGenerateResult.RawTopicGroup("并发", List.of("锁", "线程池"))),
                List.of(new SummaryGenerateResult.RawExplicitItem("确认入职时间", 4, 4)),
                List.of(new SummaryGenerateResult.RawReviewClue("复习间隙锁", "回答死锁案例不完整", 3, 4)),
                "v1",
                1000,
                300,
                "stop"));

        executor.executeGenerateSummary(job.getId(), false, null);

        // Main pipeline status MUST remain EXTRACTING (completely isolated)
        assertThat(store.findInterviewById(record.getId()).getAnalysisStatus()).isEqualTo(AnalysisStatus.EXTRACTING);
        assertThat(store.findJobById(job.getId()).getStatus()).isEqualTo(JobStatus.SUCCEEDED);

        InterviewSummary summary = store.findSummaryByInterviewId(record.getId());
        assertThat(summary.getStatus()).isEqualTo(SummaryStatus.READY);
        assertThat(summary.getActiveJobId()).isNull();
        assertThat(summary.getSummaryVersion()).isEqualTo(1);
        assertThat(summary.getSourceTranscriptVersion()).isEqualTo(2);
        assertThat(summary.getContentJson().chapters()).hasSize(2);
        // Sorted by startSeqId ASC
        assertThat(summary.getContentJson().chapters().get(0).id()).isEqualTo("ch-1");
        assertThat(summary.getContentJson().chapters().get(0).title()).isEqualTo("第一阶段");
        assertThat(summary.getContentJson().chapters().get(1).id()).isEqualTo("ch-2");
        // seq 4 has a MERGED child (seq 5 ending at 25000ms), so effectiveEndMs == 25000L
        assertThat(summary.getContentJson().chapters().get(1).endMs()).isEqualTo(25000L);
        assertThat(summary.getContentJson().followUps().reviewClues().get(0).id()).isEqualTo("clue-1");
        assertThat(summary.getContentJson().followUps().reviewClues().get(0).endMs()).isEqualTo(25000L);
    }

    @Test
    void rejectsOverlappingOrBoundarySharingChaptersAndPreservesOldSummary() {
        InterviewRecord record = seedInterview(AnalysisStatus.COMPLETED, 2);
        seedSegments(record.getId());
        SummaryContent oldContent = existingSummaryContent("保留的旧总结");
        AnalysisJob job = seedSummaryJob(record.getId(), 2, oldContent);

        // Chapter 1 ends at seq 2, Chapter 2 starts at seq 2 (shared boundary violates curr.start > prev.end)
        when(llmClient.generateSummary(any(), any(), any())).thenReturn(new SummaryGenerateResult(
                "新总结",
                List.of(
                        new SummaryGenerateResult.RawChapter("阶段1", "简介1", 1, 2),
                        new SummaryGenerateResult.RawChapter("阶段2", "简介2", 2, 4)),
                List.of(),
                List.of(),
                List.of(),
                "v1",
                500,
                150,
                "stop"));

        executor.executeGenerateSummary(job.getId(), false, null);

        assertThat(store.findInterviewById(record.getId()).getAnalysisStatus()).isEqualTo(AnalysisStatus.COMPLETED);
        assertThat(store.findJobById(job.getId()).getStatus()).isEqualTo(JobStatus.FAILED);

        InterviewSummary summary = store.findSummaryByInterviewId(record.getId());
        assertThat(summary.getStatus()).isEqualTo(SummaryStatus.FAILED);
        assertThat(summary.getActiveJobId()).isNull();
        assertThat(summary.getLastErrorMessage()).contains("重叠");
        assertThat(summary.getContentJson().overview()).isEqualTo("保留的旧总结");
    }

    @Test
    void skipsLlmAndRestoresStatusWhenTranscriptChangedBeforeExecution() {
        InterviewRecord record = seedInterview(AnalysisStatus.COMPLETED, 2);
        seedSegments(record.getId());
        AnalysisJob job = seedSummaryJob(record.getId(), 2, existingSummaryContent("旧总结"));

        // Transcript updated while job was queued
        store.incrementTranscriptVersion(record.getId());

        executor.executeGenerateSummary(job.getId(), false, null);

        verify(llmClient, never()).generateSummary(any(), any(), any());
        assertThat(store.findJobById(job.getId()).getStatus()).isEqualTo(JobStatus.CANCELLED);
        InterviewSummary summary = store.findSummaryByInterviewId(record.getId());
        assertThat(summary.getStatus()).isEqualTo(SummaryStatus.READY);
        assertThat(summary.getActiveJobId()).isNull();
        assertThat(summary.getContentJson().overview()).isEqualTo("旧总结");
    }

    @Test
    void preservesExistingSummaryWhenTranscriptChangesDuringLlmRun() {
        InterviewRecord record = seedInterview(AnalysisStatus.COMPLETED, 2);
        seedSegments(record.getId());
        AnalysisJob job = seedSummaryJob(record.getId(), 2, existingSummaryContent("旧总结"));

        when(llmClient.generateSummary(any(), any(), any())).thenAnswer(inv -> {
            // Simulate user saving transcript while LLM call is in flight
            store.incrementTranscriptVersion(record.getId());
            return validResult("过期的新总结");
        });

        executor.executeGenerateSummary(job.getId(), false, null);

        assertThat(store.findJobById(job.getId()).getStatus()).isEqualTo(JobStatus.CANCELLED);
        InterviewSummary summary = store.findSummaryByInterviewId(record.getId());
        assertThat(summary.getStatus()).isEqualTo(SummaryStatus.READY);
        assertThat(summary.getActiveJobId()).isNull();
        assertThat(summary.getContentJson().overview()).isEqualTo("旧总结");
    }

    @Test
    void commitsFirstSummaryWhenTranscriptChangesDuringLlmRunWithNoExistingSummary() {
        InterviewRecord record = seedInterview(AnalysisStatus.READY_FOR_EXTRACT, 2);
        seedSegments(record.getId());
        AnalysisJob job = seedSummaryJob(record.getId(), 2, null);

        when(llmClient.generateSummary(any(), any(), any())).thenAnswer(inv -> {
            store.incrementTranscriptVersion(record.getId());
            return validResult("首版总结");
        });

        executor.executeGenerateSummary(job.getId(), false, null);

        assertThat(store.findJobById(job.getId()).getStatus()).isEqualTo(JobStatus.SUCCEEDED);
        InterviewSummary summary = store.findSummaryByInterviewId(record.getId());
        assertThat(summary.getStatus()).isEqualTo(SummaryStatus.READY);
        assertThat(summary.getActiveJobId()).isNull();
        assertThat(summary.getSourceTranscriptVersion()).isEqualTo(2);
        assertThat(summary.getContentJson().overview()).isEqualTo("首版总结");
        // Current transcript version is 3, so caller derives summaryStale == true
        assertThat(store.findInterviewById(record.getId()).getTranscriptVersion()).isEqualTo(3);
    }

    @Test
    void dlqLeaseReaperCompensatorRecoveryAndQueueRejectionNeverTouchMainAnalysisStatus() {
        // 1. DLQ
        InterviewRecord r1 = seedInterview(AnalysisStatus.COMPLETED, 1);
        AnalysisJob j1 = seedSummaryJob(r1.getId(), 1, existingSummaryContent("old1"));
        AnalysisDlqConsumer dlq = new AnalysisDlqConsumer(store, txManager);
        dlq.handleDeadLetter(new AnalysisJobMessage(j1.getId(), r1.getId(), JobType.GENERATE_SUMMARY, false));
        assertThat(store.findInterviewById(r1.getId()).getAnalysisStatus()).isEqualTo(AnalysisStatus.COMPLETED);
        assertThat(store.findSummaryByInterviewId(r1.getId()).getStatus()).isEqualTo(SummaryStatus.FAILED);
        assertThat(store.findSummaryByInterviewId(r1.getId()).getActiveJobId()).isNull();

        // 2. LeaseReaper exhausted
        InterviewRecord r2 = seedInterview(AnalysisStatus.EXTRACTING, 1);
        AnalysisJob j2 = seedSummaryJob(r2.getId(), 1, existingSummaryContent("old2"));
        j2.setStatus(JobStatus.RUNNING);
        j2.setExecutionVersion(2);
        j2.setRecoveryCount(3);
        j2.setLeaseExpireAt(LocalDateTime.now().minusMinutes(1));
        AnalysisJobLeaseReaper reaper = new AnalysisJobLeaseReaper(
                store, mock(RocketMqAnalysisDispatcher.class), new AnalysisRecoveryProperties(), txManager);
        assertThat(reaper.reapExpiredJobs(LocalDateTime.now())).isEqualTo(1);
        assertThat(store.findInterviewById(r2.getId()).getAnalysisStatus()).isEqualTo(AnalysisStatus.EXTRACTING);
        assertThat(store.findSummaryByInterviewId(r2.getId()).getStatus()).isEqualTo(SummaryStatus.FAILED);
        assertThat(store.findSummaryByInterviewId(r2.getId()).getActiveJobId()).isNull();

        // 3. MQ Compensator send exhausted
        InterviewRecord r3 = seedInterview(AnalysisStatus.READY_FOR_EXTRACT, 1);
        AnalysisJob j3 = seedSummaryJob(r3.getId(), 1, null);
        j3.setMqSendStatus(MqSendStatus.PENDING);
        j3.setMqSendRetryCount(5);
        j3.setCreatedAt(LocalDateTime.now().minusMinutes(5));
        AnalysisJobMqCompensator compensator = new AnalysisJobMqCompensator(
                store, mock(RocketMqAnalysisDispatcher.class), new AnalysisMqProperties(), txManager);
        assertThat(compensator.compensatePendingJobs(LocalDateTime.now())).isEqualTo(1);
        assertThat(store.findInterviewById(r3.getId()).getAnalysisStatus()).isEqualTo(AnalysisStatus.READY_FOR_EXTRACT);
        assertThat(store.findSummaryByInterviewId(r3.getId()).getStatus()).isEqualTo(SummaryStatus.FAILED);

        // 4. ThreadPool recovery runner on startup
        InterviewRecord r4 = seedInterview(AnalysisStatus.COMPLETED, 1);
        AnalysisJob j4 = seedSummaryJob(r4.getId(), 1, null);
        j4.setStatus(JobStatus.RUNNING);
        AnalysisRecoveryRunner recoveryRunner = new AnalysisRecoveryRunner(
                store, mock(AnalysisDispatcher.class), txManager);
        recoveryRunner.recoverIncompleteJobs();
        assertThat(store.findInterviewById(r4.getId()).getAnalysisStatus()).isEqualTo(AnalysisStatus.COMPLETED);
        assertThat(store.findSummaryByInterviewId(r4.getId()).getStatus()).isEqualTo(SummaryStatus.FAILED);

        // 5. ThreadPool queue rejection
        InterviewRecord r5 = seedInterview(AnalysisStatus.COMPLETED, 1);
        AnalysisJob j5 = seedSummaryJob(r5.getId(), 1, null);
        ThreadPoolAnalysisDispatcher tpDispatcher = new ThreadPoolAnalysisDispatcher(
                store,
                cmd -> {
                    throw new RejectedExecutionException("full");
                },
                mock(StageOneExecutor.class),
                mock(StageTwoExecutor.class),
                executor,
                txManager);
        tpDispatcher.dispatchSummaryJob(j5.getId(), r5.getId());
        assertThat(store.findInterviewById(r5.getId()).getAnalysisStatus()).isEqualTo(AnalysisStatus.COMPLETED);
        assertThat(store.findSummaryByInterviewId(r5.getId()).getStatus()).isEqualTo(SummaryStatus.FAILED);
    }

    private InterviewRecord seedInterview(AnalysisStatus status, int transcriptVersion) {
        InterviewRecord record = new InterviewRecord();
        record.setInterviewType(InterviewType.TECH_JOB);
        record.setAnalysisStatus(status);
        record.setTranscriptVersion(transcriptVersion);
        return store.saveInterview(record);
    }

    private void seedSegments(Long interviewId) {
        TranscriptSegment s1 = segment(1, 0L, 4000L, SegmentStatus.ACTIVE, null, "自我介绍开始");
        TranscriptSegment s2 = segment(2, 4000L, 9000L, SegmentStatus.ACTIVE, null, "自我介绍结束");
        TranscriptSegment s3 = segment(3, 10000L, 15000L, SegmentStatus.ACTIVE, null, "技术深挖开始");
        TranscriptSegment s4 = segment(4, 15000L, 20000L, SegmentStatus.ACTIVE, null, "技术深挖结束");
        TranscriptSegment s5 = segment(5, 20000L, 25000L, SegmentStatus.MERGED, 4, "合并到第4句");
        store.seedSegments(interviewId, List.of(s1, s2, s3, s4, s5));
    }

    private static TranscriptSegment segment(
            int seqId, long startMs, long endMs, SegmentStatus status, Integer mergedInto, String text) {
        TranscriptSegment seg = new TranscriptSegment();
        seg.setSeqId(seqId);
        seg.setStartMs(startMs);
        seg.setEndMs(endMs);
        seg.setSpeakerId("0");
        seg.setRawSpeakerId("0");
        seg.setRawText(text);
        seg.setEditedText(text);
        seg.setStatus(status);
        seg.setMergedIntoSeqId(mergedInto);
        return seg;
    }

    private AnalysisJob seedSummaryJob(Long interviewId, int inputVersion, SummaryContent existing) {
        InterviewSummary summary = store.lockOrInitSummary(interviewId);
        if (existing != null) {
            summary.setContentJson(existing);
            summary.setStatus(SummaryStatus.READY);
            summary.setSourceTranscriptVersion(1);
            summary.setSummaryVersion(1);
        }
        AnalysisJob job = new AnalysisJob();
        job.setInterviewId(interviewId);
        job.setJobType(JobType.GENERATE_SUMMARY);
        job.setStatus(JobStatus.QUEUED);
        job.setCurrentStage(JobStage.SUMMARIZING);
        job.setInputTranscriptVersion(inputVersion);
        store.insertJob(job);
        store.beginSummaryGeneration(interviewId, job.getId());
        return job;
    }

    private static SummaryContent existingSummaryContent(String overview) {
        return new SummaryContent(
                overview,
                List.of(new SummaryContent.Chapter("ch-1", "Old", "Old summary", 1, 2, 0L, 9000L)),
                List.of(),
                new SummaryContent.FollowUps(List.of(), List.of()));
    }

    private static SummaryGenerateResult validResult(String overview) {
        return new SummaryGenerateResult(
                overview,
                List.of(new SummaryGenerateResult.RawChapter("阶段1", "简介1", 1, 4)),
                List.of(),
                List.of(),
                List.of(),
                "v1",
                400,
                120,
                "stop");
    }
}
