package com.interviewreplay.pipeline;

import com.interviewreplay.common.AnalysisStatus;
import com.interviewreplay.common.JobStage;
import com.interviewreplay.entity.AnalysisJob;
import com.interviewreplay.entity.InterviewRecord;
import com.interviewreplay.service.InterviewCleanupService;
import com.interviewreplay.service.MultipartAudioUploadService;
import java.time.LocalDateTime;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Single-instance startup recovery runner.
 * Scans QUEUED / RUNNING analysis jobs left behind by a previous process shutdown:
 * - Deleted interviews -> mark job CANCELLED.
 * - TRANSCRIBING with persisted external_task_id -> resume ASR polling without re-submitting.
 * - All other interrupted jobs -> mark job FAILED ("服务重启中断，请点击重试") and transition
 *   interview to the corresponding retryable failed state so retry never gets stuck on 409.
 */
@Component
public class AnalysisRecoveryRunner implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(AnalysisRecoveryRunner.class);
    static final String RESTART_INTERRUPTED_MESSAGE = "服务重启中断，请点击重试";

    private final PipelineStore store;
    private final ThreadPoolAnalysisDispatcher dispatcher;
    private final TransactionTemplate transactionTemplate;
    private final ObjectProvider<InterviewCleanupService> cleanupServiceProvider;
    private final ObjectProvider<MultipartAudioUploadService> multipartUploadServiceProvider;

    public AnalysisRecoveryRunner(
            PipelineStore store,
            ThreadPoolAnalysisDispatcher dispatcher,
            PlatformTransactionManager transactionManager) {
        this(store, dispatcher, transactionManager, null, null);
    }

    @Autowired
    public AnalysisRecoveryRunner(
            PipelineStore store,
            ThreadPoolAnalysisDispatcher dispatcher,
            PlatformTransactionManager transactionManager,
            ObjectProvider<InterviewCleanupService> cleanupServiceProvider,
            ObjectProvider<MultipartAudioUploadService> multipartUploadServiceProvider) {
        this.store = store;
        this.dispatcher = dispatcher;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.cleanupServiceProvider = cleanupServiceProvider;
        this.multipartUploadServiceProvider = multipartUploadServiceProvider;
    }

    @Override
    public void run(ApplicationArguments args) {
        recoverIncompleteJobs();
        recoverStuckUploadSessions();
        retryPendingCleanups();
    }

    public void recoverStuckUploadSessions() {
        if (multipartUploadServiceProvider == null) {
            return;
        }
        MultipartAudioUploadService uploadService = multipartUploadServiceProvider.getIfAvailable();
        if (uploadService == null) {
            return;
        }
        try {
            int recovered = uploadService.recoverStuckCompletingSessions();
            if (recovered > 0) {
                log.info("Startup recovery handled {} stuck COMPLETING upload session(s)", recovered);
            }
        } catch (Exception ex) {
            log.warn("Startup stuck upload session recovery failed: {}", ex.getMessage());
        }
    }

    public void retryPendingCleanups() {
        if (cleanupServiceProvider == null) {
            return;
        }
        InterviewCleanupService cleanupService = cleanupServiceProvider.getIfAvailable();
        if (cleanupService == null) {
            return;
        }
        try {
            int cleaned = cleanupService.retryPendingAndFailedCleanups();
            if (cleaned > 0) {
                log.info("Startup recovery completed {} pending/failed interview cleanup(s)", cleaned);
            }
        } catch (Exception ex) {
            log.warn("Startup cleanup compensation failed: {}", ex.getMessage());
        }
    }

    public void recoverIncompleteJobs() {
        List<AnalysisJob> incompleteJobs = store.findIncompleteJobs();
        if (incompleteJobs == null || incompleteJobs.isEmpty()) {
            return;
        }
        log.info("Startup recovery found {} incomplete analysis job(s)", incompleteJobs.size());

        for (AnalysisJob job : incompleteJobs) {
            try {
                recoverSingleJob(job);
            } catch (Exception ex) {
                log.error("Failed to recover jobId={}: {}", job.getId(), ex.getMessage(), ex);
            }
        }
    }

    private void recoverSingleJob(AnalysisJob job) {
        Long jobId = job.getId();
        Long interviewId = job.getInterviewId();
        InterviewRecord record = store.findInterviewById(interviewId);

        if (record == null || Boolean.TRUE.equals(record.getDeleted())) {
            transactionTemplate.executeWithoutResult(status ->
                    store.markJobCancelled(jobId, LocalDateTime.now()));
            log.info("Recovery cancelled orphan/deleted jobId={} for interviewId={}", jobId, interviewId);
            return;
        }

        if (job.getCurrentStage() == JobStage.TRANSCRIBING
                && job.getExternalTaskId() != null
                && !job.getExternalTaskId().isBlank()) {
            transactionTemplate.executeWithoutResult(status ->
                    store.updateInterviewStatusIfNotDeleted(interviewId, AnalysisStatus.TRANSCRIBING, null, true));
            log.info("Recovery resuming ASR polling for jobId={}, interviewId={}, externalTaskId={}",
                    jobId, interviewId, job.getExternalTaskId());
            dispatcher.resumeAsrPolling(jobId, interviewId);
            return;
        }

        AnalysisStatus failedStatus = resolveFailedStatus(job);
        transactionTemplate.executeWithoutResult(status -> {
            store.markJobFailed(jobId, RESTART_INTERRUPTED_MESSAGE, LocalDateTime.now());
            store.updateInterviewStatusIfNotDeleted(interviewId, failedStatus, RESTART_INTERRUPTED_MESSAGE, false);
        });
        log.info("Recovery marked interrupted jobId={} as FAILED and interviewId={} as {}",
                jobId, interviewId, failedStatus);
    }

    private static AnalysisStatus resolveFailedStatus(AnalysisJob job) {
        if (job.getCurrentStage() != null) {
            return switch (job.getCurrentStage()) {
                case TRANSCODING, TRANSCRIBING -> AnalysisStatus.TRANSCRIBE_FAILED;
                case PROOFREADING -> AnalysisStatus.PROOFREAD_FAILED;
                case EXTRACTING -> AnalysisStatus.EXTRACT_FAILED;
            };
        }
        if (job.getJobType() != null) {
            return ThreadPoolAnalysisDispatcher.failedStatusFor(job.getJobType());
        }
        return AnalysisStatus.TRANSCRIBE_FAILED;
    }
}
