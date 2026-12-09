package com.interviewreplay.pipeline;

import com.interviewreplay.common.AnalysisStatus;
import com.interviewreplay.common.BusinessException;
import com.interviewreplay.common.ErrorCode;
import com.interviewreplay.common.JobStage;
import com.interviewreplay.common.JobStatus;
import com.interviewreplay.common.JobType;
import com.interviewreplay.entity.AnalysisJob;
import com.interviewreplay.entity.InterviewRecord;
import java.time.LocalDateTime;
import java.util.EnumSet;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
@ConditionalOnProperty(
        prefix = "analysis.dispatcher",
        name = "mode",
        havingValue = "thread-pool",
        matchIfMissing = true)
public class ThreadPoolAnalysisDispatcher implements AnalysisDispatcher {

    private static final Logger log = LoggerFactory.getLogger(ThreadPoolAnalysisDispatcher.class);
    private static final String QUEUE_FULL_MESSAGE = "分析任务队列已满，请稍后重试";

    private static final Set<AnalysisStatus> TRANSCRIBE_ALLOWED =
            EnumSet.of(AnalysisStatus.PENDING, AnalysisStatus.TRANSCRIBE_FAILED);
    private static final Set<AnalysisStatus> PROOFREAD_ALLOWED =
            EnumSet.of(AnalysisStatus.PROOFREAD_FAILED, AnalysisStatus.READY_FOR_EXTRACT);
    private static final Set<AnalysisStatus> EXTRACT_ALLOWED =
            EnumSet.of(AnalysisStatus.READY_FOR_EXTRACT, AnalysisStatus.COMPLETED, AnalysisStatus.EXTRACT_FAILED);

    private final PipelineStore store;
    private final Executor analysisTaskExecutor;
    private final StageOneExecutor stageOneExecutor;
    private final StageTwoExecutor stageTwoExecutor;
    private final SummaryExecutor summaryExecutor;
    private final TransactionTemplate transactionTemplate;
    private final TransactionTemplate requiresNewTransactionTemplate;

    public ThreadPoolAnalysisDispatcher(
            PipelineStore store,
            @Qualifier(AnalysisExecutorConfig.ANALYSIS_TASK_EXECUTOR) Executor analysisTaskExecutor,
            StageOneExecutor stageOneExecutor,
            StageTwoExecutor stageTwoExecutor,
            PlatformTransactionManager transactionManager) {
        this(store, analysisTaskExecutor, stageOneExecutor, stageTwoExecutor, null, transactionManager);
    }

    @Autowired
    public ThreadPoolAnalysisDispatcher(
            PipelineStore store,
            @Qualifier(AnalysisExecutorConfig.ANALYSIS_TASK_EXECUTOR) Executor analysisTaskExecutor,
            StageOneExecutor stageOneExecutor,
            StageTwoExecutor stageTwoExecutor,
            SummaryExecutor summaryExecutor,
            PlatformTransactionManager transactionManager) {
        this.store = store;
        this.analysisTaskExecutor = analysisTaskExecutor;
        this.stageOneExecutor = stageOneExecutor;
        this.stageTwoExecutor = stageTwoExecutor;
        this.summaryExecutor = summaryExecutor;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.requiresNewTransactionTemplate = new TransactionTemplate(transactionManager);
        this.requiresNewTransactionTemplate.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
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
            // Retrying a failed extraction does not require re-confirming overwrite.
            return dispatchExtractQa(interviewId, true);
        }
        throw new BusinessException(ErrorCode.INVALID_STATE);
    }

    /**
     * Used by startup recovery to resume polling an already-submitted ASR external task.
     */
    @Override
    public void resumeAsrPolling(Long jobId, Long interviewId) {
        submitToExecutor(jobId, interviewId, JobType.TRANSCRIBE_AND_PROOFREAD, true);
    }

    @Override
    public void dispatchSummaryJob(Long jobId, Long interviewId) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    if (status == TransactionSynchronization.STATUS_COMMITTED) {
                        submitToExecutor(jobId, interviewId, JobType.GENERATE_SUMMARY, false);
                    }
                }
            });
        } else {
            submitToExecutor(jobId, interviewId, JobType.GENERATE_SUMMARY, false);
        }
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
            job.setCreatedAt(LocalDateTime.now());
            store.insertJob(job);

            return job.getId();
        });

        // Dispatch ONLY after the transaction has completed and released its JDBC connection.
        // Calling submitToExecutor inside afterCommit() would still hold the HikariCP connection
        // while handleRejectedExecution() opens a REQUIRES_NEW transaction, causing connection-pool deadlock.
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    if (status == TransactionSynchronization.STATUS_COMMITTED) {
                        submitToExecutor(jobId, interviewId, jobType, false);
                    }
                }
            });
        } else {
            submitToExecutor(jobId, interviewId, jobType, false);
        }
        return jobId;
    }

    private void submitToExecutor(Long jobId, Long interviewId, JobType jobType, boolean resumeAsrPolling) {
        try {
            analysisTaskExecutor.execute(() -> runTask(jobId, jobType, resumeAsrPolling));
        } catch (RejectedExecutionException ex) {
            handleRejectedExecution(jobId, interviewId, jobType, ex);
        }
    }

    private void runTask(Long jobId, JobType jobType, boolean resumeAsrPolling) {
        if (resumeAsrPolling) {
            stageOneExecutor.executeResumeAsrPolling(jobId);
            return;
        }
        switch (jobType) {
            case TRANSCRIBE_AND_PROOFREAD -> stageOneExecutor.executeTranscribeAndProofread(jobId);
            case PROOFREAD_ONLY -> stageOneExecutor.executeProofreadOnly(jobId);
            case EXTRACT_QA -> stageTwoExecutor.executeExtractQa(jobId);
            case GENERATE_SUMMARY -> {
                if (summaryExecutor == null) {
                    throw new IllegalStateException("SummaryExecutor is not configured");
                }
                summaryExecutor.executeGenerateSummary(jobId);
            }
        }
    }

    private void handleRejectedExecution(
            Long jobId,
            Long interviewId,
            JobType jobType,
            RejectedExecutionException ex) {
        log.warn("Analysis executor rejected jobId={}, interviewId={}, jobType={}: {}",
                jobId, interviewId, jobType, ex.getMessage());
        if (jobType == JobType.GENERATE_SUMMARY) {
            requiresNewTransactionTemplate.executeWithoutResult(status -> {
                if (store.isInterviewDeleted(interviewId)) {
                    store.markJobCancelled(jobId, LocalDateTime.now());
                    return;
                }
                store.markJobFailed(jobId, QUEUE_FULL_MESSAGE, LocalDateTime.now());
                store.markSummaryFailedIfActiveJob(interviewId, jobId, QUEUE_FULL_MESSAGE);
            });
            return;
        }
        AnalysisStatus failedStatus = failedStatusFor(jobType);
        requiresNewTransactionTemplate.executeWithoutResult(status -> {
            if (store.isInterviewDeleted(interviewId)) {
                store.markJobCancelled(jobId, LocalDateTime.now());
                return;
            }
            store.markJobFailed(jobId, QUEUE_FULL_MESSAGE, LocalDateTime.now());
            store.updateInterviewStatusIfNotDeleted(interviewId, failedStatus, QUEUE_FULL_MESSAGE, false);
        });
    }

    static AnalysisStatus failedStatusFor(JobType jobType) {
        return AnalysisDispatcher.failedStatusFor(jobType);
    }
}
