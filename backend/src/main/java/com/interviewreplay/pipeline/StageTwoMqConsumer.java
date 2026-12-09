package com.interviewreplay.pipeline;

import com.interviewreplay.common.JobStage;
import com.interviewreplay.common.JobType;
import com.interviewreplay.config.AnalysisMqProperties;
import com.interviewreplay.config.AnalysisRecoveryProperties;
import com.interviewreplay.entity.AnalysisJob;
import java.time.LocalDateTime;
import org.apache.rocketmq.client.consumer.DefaultMQPushConsumer;
import org.apache.rocketmq.spring.annotation.RocketMQMessageListener;
import org.apache.rocketmq.spring.core.RocketMQListener;
import org.apache.rocketmq.spring.core.RocketMQPushConsumerLifecycleListener;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Stage 2 RocketMQ consumer (EXTRACT_QA).
 * Runs in an independent consumer group and thread pool so Stage 1 transcoding backlogs
 * never starve lightweight QA extraction jobs.
 */
@Component
@ConditionalOnProperty(prefix = "analysis.dispatcher", name = "mode", havingValue = "rocketmq")
@RocketMQMessageListener(
        topic = "${analysis.mq.stage2-topic:interview-analysis-stage2-topic}",
        consumerGroup = "${analysis.mq.stage2-consumer-group:interview-stage2-consumer-group}",
        consumeTimeout = 15L,
        maxReconsumeTimes = 3)
public class StageTwoMqConsumer
        implements RocketMQListener<AnalysisJobMessage>, RocketMQPushConsumerLifecycleListener {

    private static final Logger log = LoggerFactory.getLogger(StageTwoMqConsumer.class);

    private final PipelineStore store;
    private final StageTwoExecutor stageTwoExecutor;
    private final SummaryExecutor summaryExecutor;
    private final AnalysisMqProperties mqProperties;
    private final AnalysisRecoveryProperties recoveryProperties;

    public StageTwoMqConsumer(
            PipelineStore store,
            StageTwoExecutor stageTwoExecutor,
            AnalysisMqProperties mqProperties) {
        this(store, stageTwoExecutor, null, mqProperties, new AnalysisRecoveryProperties());
    }

    public StageTwoMqConsumer(
            PipelineStore store,
            StageTwoExecutor stageTwoExecutor,
            AnalysisMqProperties mqProperties,
            AnalysisRecoveryProperties recoveryProperties) {
        this(store, stageTwoExecutor, null, mqProperties, recoveryProperties);
    }

    @Autowired
    public StageTwoMqConsumer(
            PipelineStore store,
            StageTwoExecutor stageTwoExecutor,
            SummaryExecutor summaryExecutor,
            AnalysisMqProperties mqProperties,
            AnalysisRecoveryProperties recoveryProperties) {
        this.store = store;
        this.stageTwoExecutor = stageTwoExecutor;
        this.summaryExecutor = summaryExecutor;
        this.mqProperties = mqProperties;
        this.recoveryProperties = recoveryProperties != null ? recoveryProperties : new AnalysisRecoveryProperties();
    }

    @Override
    public void prepareStart(DefaultMQPushConsumer consumer) {
        consumer.setConsumeThreadMin(mqProperties.getStage2ConsumeThreadMin());
        consumer.setConsumeThreadMax(mqProperties.getStage2ConsumeThreadMax());
        consumer.setConsumeTimeout(mqProperties.getStage2ConsumeTimeoutMinutes());
        consumer.setMaxReconsumeTimes(mqProperties.getMaxReconsumeTimes());
    }

    @Override
    public void onMessage(AnalysisJobMessage message) {
        if (message == null || message.getJobId() == null) {
            log.warn("StageTwoMqConsumer received invalid empty message; ignoring");
            return;
        }
        Long jobId = message.getJobId();
        JobType jobType = message.getJobType();
        if (jobType == null) {
            AnalysisJob existing = store.findJobById(jobId);
            jobType = existing != null && existing.getJobType() != null
                    ? existing.getJobType()
                    : JobType.EXTRACT_QA;
        }
        JobStage targetStage = jobType == JobType.GENERATE_SUMMARY ? JobStage.SUMMARIZING : JobStage.EXTRACTING;
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime leaseExpireAt = recoveryProperties.isLeaseEnabled()
                ? now.plusSeconds(Math.max(1L, recoveryProperties.getLeaseDurationSeconds()))
                : null;
        Integer expectedVersion = store.claimQueuedJobWithLease(jobId, targetStage, now, leaseExpireAt);
        if (expectedVersion == null) {
            log.info("StageTwoMqConsumer skipped jobId={} (already claimed or terminal)", jobId);
            return;
        }

        try {
            if (jobType == JobType.GENERATE_SUMMARY) {
                if (summaryExecutor == null) {
                    throw new IllegalStateException("SummaryExecutor is not configured");
                }
                summaryExecutor.executeGenerateSummary(jobId, true, expectedVersion);
            } else {
                stageTwoExecutor.executeExtractQa(jobId, true, expectedVersion);
            }
        } catch (RetryablePipelineException ex) {
            boolean released = store.releaseRunningJobToQueued(jobId, expectedVersion, ex.getMessage());
            log.warn("StageTwoMqConsumer retryable error on jobId={}, version={}, releasedToQueued={}: {}",
                    jobId, expectedVersion, released, ex.getMessage());
            throw ex;
        } catch (RuntimeException ex) {
            if (PipelineExceptionClassifier.isRetryable(ex)) {
                boolean released = store.releaseRunningJobToQueued(jobId, expectedVersion, ex.getMessage());
                log.warn("StageTwoMqConsumer unexpected retryable error on jobId={}, version={}, releasedToQueued={}: {}",
                        jobId, expectedVersion, released, ex.getMessage());
                throw new RetryablePipelineException(ex.getMessage(), ex);
            }
            markNonRetryableFailure(jobId, expectedVersion, message.getInterviewId(), jobType, ex);
        }
    }

    private void markNonRetryableFailure(
            Long jobId,
            Integer expectedVersion,
            Long interviewId,
            JobType jobType,
            Exception ex) {
        String reason = ex.getMessage() != null && !ex.getMessage().isBlank()
                ? ex.getMessage()
                : ex.getClass().getSimpleName();
        log.warn("StageTwoMqConsumer non-retryable error on jobId={}, jobType={}, version={}: {}",
                jobId, jobType, expectedVersion, reason);
        LocalDateTime now = LocalDateTime.now();
        if (interviewId != null && store.isInterviewDeleted(interviewId)) {
            store.markJobCancelled(jobId, now);
            return;
        }
        boolean marked = store.markJobFailed(jobId, expectedVersion, reason, now);
        if (marked && interviewId != null) {
            if (jobType == JobType.GENERATE_SUMMARY) {
                store.markSummaryFailedIfActiveJob(interviewId, jobId, reason);
            } else {
                store.markInterviewFailedIfLatestJob(
                        interviewId, jobId, AnalysisDispatcher.failedStatusFor(JobType.EXTRACT_QA), reason);
            }
        }
    }
}
