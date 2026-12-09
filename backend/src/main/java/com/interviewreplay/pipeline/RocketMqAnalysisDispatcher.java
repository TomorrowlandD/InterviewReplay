package com.interviewreplay.pipeline;

import com.interviewreplay.common.AnalysisStatus;
import com.interviewreplay.common.BusinessException;
import com.interviewreplay.common.ErrorCode;
import com.interviewreplay.common.JobStage;
import com.interviewreplay.common.JobStatus;
import com.interviewreplay.common.JobType;
import com.interviewreplay.common.MqSendStatus;
import com.interviewreplay.config.AnalysisMqProperties;
import com.interviewreplay.entity.AnalysisJob;
import com.interviewreplay.entity.InterviewRecord;
import java.time.LocalDateTime;
import java.util.EnumSet;
import java.util.Set;
import org.apache.rocketmq.client.producer.SendCallback;
import org.apache.rocketmq.client.producer.SendResult;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.apache.rocketmq.spring.support.RocketMQHeaders;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.messaging.Message;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * RocketMQ-backed AnalysisDispatcher:
 * 1. Validates state, transitions interview_record via CAS, and inserts analysis_job(QUEUED, PENDING)
 *    inside a standalone transaction (asserting no outer active transaction so HikariCP connections
 *    are guaranteed to be released before MQ I/O).
 * 2. Dispatches asynchronously via native RocketMQTemplate.asyncSend outside the transaction.
 * 3. Never blocks HTTP threads or fails HTTP 202 on sync/async broker errors; overdue PENDING jobs
 *    are picked up by AnalysisJobMqCompensator.
 */
@Service
@ConditionalOnProperty(prefix = "analysis.dispatcher", name = "mode", havingValue = "rocketmq")
public class RocketMqAnalysisDispatcher implements AnalysisDispatcher {

    private static final Logger log = LoggerFactory.getLogger(RocketMqAnalysisDispatcher.class);

    private static final Set<AnalysisStatus> TRANSCRIBE_ALLOWED =
            EnumSet.of(AnalysisStatus.PENDING, AnalysisStatus.TRANSCRIBE_FAILED);
    private static final Set<AnalysisStatus> PROOFREAD_ALLOWED =
            EnumSet.of(AnalysisStatus.PROOFREAD_FAILED, AnalysisStatus.READY_FOR_EXTRACT);
    private static final Set<AnalysisStatus> EXTRACT_ALLOWED =
            EnumSet.of(AnalysisStatus.READY_FOR_EXTRACT, AnalysisStatus.COMPLETED, AnalysisStatus.EXTRACT_FAILED);

    private final PipelineStore store;
    private final RocketMQTemplate rocketMQTemplate;
    private final AnalysisMqProperties mqProperties;
    private final TransactionTemplate transactionTemplate;

    public RocketMqAnalysisDispatcher(
            PipelineStore store,
            RocketMQTemplate rocketMQTemplate,
            AnalysisMqProperties mqProperties,
            PlatformTransactionManager transactionManager) {
        this.store = store;
        this.rocketMQTemplate = rocketMQTemplate;
        this.mqProperties = mqProperties;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    @Override
    public Long dispatchTranscribeAndProofread(Long interviewId) {
        return dispatchInternal(
                interviewId,
                TRANSCRIBE_ALLOWED,
                AnalysisStatus.TRANSCODING,
                JobType.TRANSCRIBE_AND_PROOFREAD,
                JobStage.TRANSCODING,
                true,
                false,
                true);
    }

    @Override
    public Long dispatchProofreadOnly(Long interviewId) {
        return dispatchInternal(
                interviewId,
                PROOFREAD_ALLOWED,
                AnalysisStatus.PROOFREADING,
                JobType.PROOFREAD_ONLY,
                JobStage.PROOFREADING,
                false,
                false,
                true);
    }

    @Override
    public Long dispatchExtractQa(Long interviewId, boolean confirmedOverwrite) {
        return dispatchInternal(
                interviewId,
                EXTRACT_ALLOWED,
                AnalysisStatus.EXTRACTING,
                JobType.EXTRACT_QA,
                JobStage.EXTRACTING,
                false,
                true,
                confirmedOverwrite);
    }

    @Override
    public Long dispatchRetry(Long interviewId) {
        InterviewRecord record = store.findActiveInterview(interviewId);
        if (record == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND);
        }
        AnalysisStatus status = record.getAnalysisStatus();
        if (status == AnalysisStatus.TRANSCRIBE_FAILED) {
            return dispatchTranscribeAndProofread(interviewId);
        }
        if (status == AnalysisStatus.PROOFREAD_FAILED) {
            return dispatchProofreadOnly(interviewId);
        }
        if (status == AnalysisStatus.EXTRACT_FAILED) {
            return dispatchExtractQa(interviewId, true);
        }
        throw new BusinessException(ErrorCode.INVALID_STATE);
    }

    @Override
    public void resumeAsrPolling(Long jobId, Long interviewId) {
        store.releaseRunningJobToQueued(jobId, null);
        sendAsync(jobId, interviewId, JobType.TRANSCRIBE_AND_PROOFREAD, true);
    }

    @Override
    public void dispatchSummaryJob(Long jobId, Long interviewId) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException(
                    "RocketMqAnalysisDispatcher must be invoked outside an active transaction");
        }
        sendAsync(jobId, interviewId, JobType.GENERATE_SUMMARY, false);
    }

    private Long dispatchInternal(
            Long interviewId,
            Set<AnalysisStatus> allowedStatuses,
            AnalysisStatus targetStatus,
            JobType jobType,
            JobStage initialStage,
            boolean requireOriginalAudio,
            boolean checkOverwriteConfirmation,
            boolean confirmedOverwrite) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException(
                    "RocketMqAnalysisDispatcher must be invoked outside an active transaction");
        }

        Long jobId = transactionTemplate.execute(txStatus -> {
            InterviewRecord record = store.findActiveInterview(interviewId);
            if (record == null) {
                throw new BusinessException(ErrorCode.NOT_FOUND);
            }
            AnalysisStatus currentStatus = record.getAnalysisStatus();
            if (currentStatus == null || !allowedStatuses.contains(currentStatus)) {
                throw new BusinessException(ErrorCode.INVALID_STATE);
            }
            if (requireOriginalAudio
                    && (record.getOriginalAudioKey() == null || record.getOriginalAudioKey().isBlank())) {
                throw new BusinessException(ErrorCode.INVALID_STATE);
            }
            if (checkOverwriteConfirmation
                    && Boolean.TRUE.equals(record.getQaManuallyModified())
                    && !confirmedOverwrite) {
                throw new BusinessException(ErrorCode.OVERWRITE_CONFIRMATION_REQUIRED);
            }

            boolean transitioned = store.casTransitionInterview(
                    interviewId, currentStatus, targetStatus, null, true);
            if (!transitioned) {
                throw new BusinessException(ErrorCode.INVALID_STATE);
            }

            AnalysisJob job = new AnalysisJob();
            job.setInterviewId(interviewId);
            job.setJobType(jobType);
            job.setStatus(JobStatus.QUEUED);
            job.setCurrentStage(initialStage);
            if (jobType == JobType.EXTRACT_QA) {
                int versionSnapshot = record.getTranscriptVersion() != null ? record.getTranscriptVersion() : 0;
                job.setInputTranscriptVersion(versionSnapshot);
            }
            job.setMqSendStatus(MqSendStatus.PENDING);
            job.setMqSendRetryCount(0);
            job.setCreatedAt(LocalDateTime.now());
            store.insertJob(job);

            return job.getId();
        });

        // Standalone transaction has committed and returned its JDBC connection to HikariCP.
        sendAsync(jobId, interviewId, jobType, false);
        return jobId;
    }

    public void sendAsync(Long jobId, Long interviewId, JobType jobType, boolean resumeAsrPolling) {
        String topic = resolveTopic(jobType);
        AnalysisJobMessage payload = new AnalysisJobMessage(jobId, interviewId, jobType, resumeAsrPolling);
        Message<AnalysisJobMessage> message = MessageBuilder.withPayload(payload)
                .setHeader(RocketMQHeaders.KEYS, String.valueOf(jobId))
                .build();

        try {
            rocketMQTemplate.asyncSend(topic, message, new SendCallback() {
                @Override
                public void onSuccess(SendResult sendResult) {
                    String msgId = sendResult != null ? sendResult.getMsgId() : null;
                    try {
                        store.markJobMqSent(jobId, msgId, LocalDateTime.now());
                    } catch (Exception ex) {
                        log.warn("Failed to mark jobId={} as SENT (msgId={}): {}", jobId, msgId, ex.getMessage());
                    }
                }

                @Override
                public void onException(Throwable e) {
                    log.warn("RocketMQ asyncSend callback failed for jobId={}, topic={}: {}",
                            jobId, topic, e != null ? e.getMessage() : "unknown");
                }
            });
        } catch (Exception ex) {
            log.warn("RocketMQ asyncSend threw synchronously for jobId={}, topic={}: {}",
                    jobId, topic, ex.getMessage());
        }
    }

    public String resolveTopic(JobType jobType) {
        return switch (jobType) {
            case TRANSCRIBE_AND_PROOFREAD, PROOFREAD_ONLY -> mqProperties.getStage1Topic();
            case EXTRACT_QA, GENERATE_SUMMARY -> mqProperties.getStage2Topic();
        };
    }
}
