package com.interviewreplay.pipeline;

import com.interviewreplay.common.AnalysisStatus;
import com.interviewreplay.common.JobType;
import com.interviewreplay.entity.AnalysisJob;
import java.time.LocalDateTime;
import org.apache.rocketmq.spring.annotation.RocketMQMessageListener;
import org.apache.rocketmq.spring.core.RocketMQListener;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Dead-letter queue handler for Stage 1 and Stage 2 RocketMQ consumer groups.
 * Transitions exhausted non-terminal jobs to FAILED and updates interview_record
 * ONLY when the dead-lettered jobId is still the latest job for that interview
 * and the interview is still in an active in-progress state.
 */
@Component
@ConditionalOnProperty(prefix = "analysis.dispatcher", name = "mode", havingValue = "rocketmq")
public class AnalysisDlqConsumer {

    private static final Logger log = LoggerFactory.getLogger(AnalysisDlqConsumer.class);
    static final String DLQ_EXHAUSTED_MESSAGE = "任务多次重试后仍失败（进入死信队列），请稍后点击重试";

    private final PipelineStore store;
    private final TransactionTemplate transactionTemplate;

    public AnalysisDlqConsumer(PipelineStore store, PlatformTransactionManager transactionManager) {
        this.store = store;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    public void handleDeadLetter(AnalysisJobMessage message) {
        if (message == null || message.getJobId() == null) {
            log.warn("AnalysisDlqConsumer received invalid empty dead-letter message; ignoring");
            return;
        }
        Long jobId = message.getJobId();
        AnalysisJob job = store.findJobById(jobId);
        if (job == null) {
            log.warn("AnalysisDlqConsumer ignored unknown jobId={}", jobId);
            return;
        }
        Long interviewId = job.getInterviewId();
        JobType jobType = job.getJobType() != null ? job.getJobType() : message.getJobType();
        boolean isSummaryJob = jobType == JobType.GENERATE_SUMMARY;
        AnalysisStatus failedStatus = isSummaryJob ? null : resolveFailedStatus(job, jobType);
        LocalDateTime now = LocalDateTime.now();

        transactionTemplate.executeWithoutResult(status -> {
            if (store.isInterviewDeleted(interviewId)) {
                store.markJobCancelled(jobId, now);
                log.info("DLQ cancelled jobId={} because interviewId={} is deleted", jobId, interviewId);
                return;
            }
            boolean markedJobFailed = store.markJobFailed(jobId, DLQ_EXHAUSTED_MESSAGE, now);
            if (isSummaryJob) {
                boolean updatedSummary = store.markSummaryFailedIfActiveJob(interviewId, jobId, DLQ_EXHAUSTED_MESSAGE);
                log.error("ALERT: DLQ handled summary jobId={}, interviewId={}, markedJobFailed={}, updatedSummary={}",
                        jobId, interviewId, markedJobFailed, updatedSummary);
            } else {
                boolean updatedInterview = store.markInterviewFailedIfLatestJob(
                        interviewId, jobId, failedStatus, DLQ_EXHAUSTED_MESSAGE);
                log.error("ALERT: DLQ handled jobId={}, interviewId={}, markedJobFailed={}, updatedInterview={}",
                        jobId, interviewId, markedJobFailed, updatedInterview);
            }
        });
    }

    private static AnalysisStatus resolveFailedStatus(AnalysisJob job, JobType jobType) {
        if (job.getCurrentStage() != null) {
            return switch (job.getCurrentStage()) {
                case TRANSCODING, TRANSCRIBING -> AnalysisStatus.TRANSCRIBE_FAILED;
                case PROOFREADING -> AnalysisStatus.PROOFREAD_FAILED;
                case EXTRACTING -> AnalysisStatus.EXTRACT_FAILED;
                case SUMMARIZING -> throw new IllegalStateException(
                        "SUMMARIZING does not map to InterviewRecord.analysisStatus");
            };
        }
        if (jobType != null) {
            return AnalysisDispatcher.failedStatusFor(jobType);
        }
        return AnalysisStatus.TRANSCRIBE_FAILED;
    }

    @Component
    @ConditionalOnProperty(prefix = "analysis.dispatcher", name = "mode", havingValue = "rocketmq")
    @RocketMQMessageListener(
            topic = "%DLQ%${analysis.mq.stage1-consumer-group:interview-stage1-consumer-group}",
            consumerGroup = "${analysis.mq.stage1-consumer-group:interview-stage1-consumer-group}-dlq-handler")
    public static class StageOneDlqListener implements RocketMQListener<AnalysisJobMessage> {

        private final AnalysisDlqConsumer delegate;

        public StageOneDlqListener(AnalysisDlqConsumer delegate) {
            this.delegate = delegate;
        }

        @Override
        public void onMessage(AnalysisJobMessage message) {
            delegate.handleDeadLetter(message);
        }
    }

    @Component
    @ConditionalOnProperty(prefix = "analysis.dispatcher", name = "mode", havingValue = "rocketmq")
    @RocketMQMessageListener(
            topic = "%DLQ%${analysis.mq.stage2-consumer-group:interview-stage2-consumer-group}",
            consumerGroup = "${analysis.mq.stage2-consumer-group:interview-stage2-consumer-group}-dlq-handler")
    public static class StageTwoDlqListener implements RocketMQListener<AnalysisJobMessage> {

        private final AnalysisDlqConsumer delegate;

        public StageTwoDlqListener(AnalysisDlqConsumer delegate) {
            this.delegate = delegate;
        }

        @Override
        public void onMessage(AnalysisJobMessage message) {
            delegate.handleDeadLetter(message);
        }
    }
}
