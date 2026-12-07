package com.interviewreplay.pipeline;

import com.interviewreplay.common.AnalysisStatus;
import com.interviewreplay.common.JobStage;
import com.interviewreplay.common.JobType;
import com.interviewreplay.config.AnalysisMqProperties;
import java.time.LocalDateTime;
import org.apache.rocketmq.client.consumer.DefaultMQPushConsumer;
import org.apache.rocketmq.spring.annotation.RocketMQMessageListener;
import org.apache.rocketmq.spring.core.RocketMQListener;
import org.apache.rocketmq.spring.core.RocketMQPushConsumerLifecycleListener;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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
    private final AnalysisMqProperties mqProperties;

    public StageTwoMqConsumer(
            PipelineStore store,
            StageTwoExecutor stageTwoExecutor,
            AnalysisMqProperties mqProperties) {
        this.store = store;
        this.stageTwoExecutor = stageTwoExecutor;
        this.mqProperties = mqProperties;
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
        if (!store.claimQueuedJob(jobId, JobStage.EXTRACTING, LocalDateTime.now())) {
            log.info("StageTwoMqConsumer skipped jobId={} (already claimed or terminal)", jobId);
            return;
        }

        try {
            stageTwoExecutor.executeExtractQa(jobId, true);
        } catch (RetryablePipelineException ex) {
            boolean released = store.releaseRunningJobToQueued(jobId, ex.getMessage());
            log.warn("StageTwoMqConsumer retryable error on jobId={}, releasedToQueued={}: {}",
                    jobId, released, ex.getMessage());
            throw ex;
        } catch (RuntimeException ex) {
            if (PipelineExceptionClassifier.isRetryable(ex)) {
                boolean released = store.releaseRunningJobToQueued(jobId, ex.getMessage());
                log.warn("StageTwoMqConsumer unexpected retryable error on jobId={}, releasedToQueued={}: {}",
                        jobId, released, ex.getMessage());
                throw new RetryablePipelineException(ex.getMessage(), ex);
            }
            markNonRetryableFailure(jobId, message.getInterviewId(), ex);
        }
    }

    private void markNonRetryableFailure(Long jobId, Long interviewId, Exception ex) {
        String reason = ex.getMessage() != null && !ex.getMessage().isBlank()
                ? ex.getMessage()
                : ex.getClass().getSimpleName();
        log.warn("StageTwoMqConsumer non-retryable error on jobId={}: {}", jobId, reason);
        LocalDateTime now = LocalDateTime.now();
        if (interviewId != null && store.isInterviewDeleted(interviewId)) {
            store.markJobCancelled(jobId, now);
            return;
        }
        store.markJobFailed(jobId, reason, now);
        if (interviewId != null) {
            store.markInterviewFailedIfLatestJob(
                    interviewId, jobId, AnalysisDispatcher.failedStatusFor(JobType.EXTRACT_QA), reason);
        }
    }
}
