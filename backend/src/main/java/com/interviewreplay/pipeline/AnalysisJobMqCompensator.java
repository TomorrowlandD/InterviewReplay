package com.interviewreplay.pipeline;

import com.interviewreplay.common.AnalysisStatus;
import com.interviewreplay.common.JobStatus;
import com.interviewreplay.common.JobType;
import com.interviewreplay.config.AnalysisMqProperties;
import com.interviewreplay.entity.AnalysisJob;
import java.time.LocalDateTime;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Periodically scans overdue PENDING analysis_job records and re-dispatches them to RocketMQ.
 * When mq_send_retry_count reaches the configured ceiling, marks both analysis_job and the
 * latest interview_record as FAILED so jobs never spin forever.
 */
@Component
@EnableScheduling
@ConditionalOnProperty(prefix = "analysis.dispatcher", name = "mode", havingValue = "rocketmq")
public class AnalysisJobMqCompensator {

    private static final Logger log = LoggerFactory.getLogger(AnalysisJobMqCompensator.class);
    static final String SEND_EXHAUSTED_MESSAGE = "消息队列投递多次失败，请稍后点击重试";

    private final PipelineStore store;
    private final RocketMqAnalysisDispatcher dispatcher;
    private final AnalysisMqProperties mqProperties;
    private final TransactionTemplate transactionTemplate;

    public AnalysisJobMqCompensator(
            PipelineStore store,
            RocketMqAnalysisDispatcher dispatcher,
            AnalysisMqProperties mqProperties,
            PlatformTransactionManager transactionManager) {
        this.store = store;
        this.dispatcher = dispatcher;
        this.mqProperties = mqProperties;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    @Scheduled(fixedDelayString = "${analysis.mq.compensate-interval-ms:10000}")
    public void compensatePendingJobs() {
        compensatePendingJobs(LocalDateTime.now());
    }

    public int compensatePendingJobs(LocalDateTime now) {
        LocalDateTime cutoff = now.minusSeconds(Math.max(0L, mqProperties.getCompensateDelaySeconds()));
        List<AnalysisJob> pendingJobs = store.findPendingMqJobsCreatedBefore(cutoff, mqProperties.getCompensateBatchSize());
        if (pendingJobs == null || pendingJobs.isEmpty()) {
            return 0;
        }

        int processed = 0;
        for (AnalysisJob job : pendingJobs) {
            if (job.getStatus() != JobStatus.QUEUED) {
                continue;
            }
            Long jobId = job.getId();
            Long interviewId = job.getInterviewId();

            if (store.isInterviewDeleted(interviewId)) {
                store.markJobCancelled(jobId, now);
                log.info("Compensator cancelled pending MQ jobId={} because interviewId={} is deleted",
                        jobId, interviewId);
                processed++;
                continue;
            }

            int retryCount = job.getMqSendRetryCount() != null ? job.getMqSendRetryCount() : 0;
            if (retryCount >= mqProperties.getCompensateMaxRetries()) {
                markSendExhausted(job, now);
                processed++;
                continue;
            }

            if (store.recordJobMqSendAttempt(jobId, now)) {
                log.info("Compensator re-dispatching pending jobId={} (attempt {}/{})",
                        jobId, retryCount + 1, mqProperties.getCompensateMaxRetries());
                dispatcher.sendAsync(jobId, interviewId, job.getJobType(), false);
                processed++;
            }
        }
        return processed;
    }

    private void markSendExhausted(AnalysisJob job, LocalDateTime now) {
        Long jobId = job.getId();
        Long interviewId = job.getInterviewId();
        boolean isSummaryJob = job.getJobType() == JobType.GENERATE_SUMMARY;
        AnalysisStatus failedStatus = isSummaryJob ? null : AnalysisDispatcher.failedStatusFor(job.getJobType());
        transactionTemplate.executeWithoutResult(status -> {
            if (store.isInterviewDeleted(interviewId)) {
                store.markJobCancelled(jobId, now);
                return;
            }
            boolean marked = store.markJobMqSendFailed(jobId, SEND_EXHAUSTED_MESSAGE, now);
            if (marked) {
                if (isSummaryJob) {
                    store.markSummaryFailedIfActiveJob(interviewId, jobId, SEND_EXHAUSTED_MESSAGE);
                } else {
                    store.markInterviewFailedIfLatestJob(interviewId, jobId, failedStatus, SEND_EXHAUSTED_MESSAGE);
                }
            }
        });
        log.error("ALERT: RocketMQ send retries exhausted for jobId={}, interviewId={}, jobType={}; marked FAILED",
                jobId, interviewId, job.getJobType());
    }
}
