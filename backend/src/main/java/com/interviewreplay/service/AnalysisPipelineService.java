package com.interviewreplay.service;

import com.interviewreplay.common.AnalysisStatus;
import com.interviewreplay.common.BusinessException;
import com.interviewreplay.common.ErrorCode;
import com.interviewreplay.entity.AnalysisJob;
import com.interviewreplay.entity.InterviewRecord;
import com.interviewreplay.entity.dto.AnalysisStatusView;
import com.interviewreplay.entity.dto.JobAccepted;
import com.interviewreplay.entity.dto.JobSummary;
import com.interviewreplay.entity.dto.StageChanged;
import com.interviewreplay.pipeline.AnalysisDispatcher;
import com.interviewreplay.pipeline.PipelineStore;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class AnalysisPipelineService {

    private final PipelineStore store;
    private final AnalysisDispatcher analysisDispatcher;
    private final TransactionTemplate transactionTemplate;

    public AnalysisPipelineService(
            PipelineStore store,
            AnalysisDispatcher analysisDispatcher,
            PlatformTransactionManager transactionManager) {
        this.store = store;
        this.analysisDispatcher = analysisDispatcher;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    public AnalysisStatusView getAnalysisStatus(Long interviewId) {
        InterviewRecord record = store.findActiveInterview(interviewId);
        if (record == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND);
        }

        int qaCount = record.getQaCount() != null ? record.getQaCount() : 0;
        int transcriptVersion = record.getTranscriptVersion() != null ? record.getTranscriptVersion() : 0;
        Integer qaSourceVersion = record.getQaSourceVersion();
        boolean transcriptStale = qaSourceVersion != null && !qaSourceVersion.equals(transcriptVersion);

        AnalysisJob latestJob = store.findLatestJob(interviewId);
        JobSummary latestJobSummary = latestJob == null ? null : new JobSummary(
                latestJob.getId(),
                latestJob.getJobType(),
                latestJob.getStatus(),
                latestJob.getCurrentStage(),
                latestJob.getErrorMessage(),
                latestJob.getStartedAt(),
                latestJob.getFinishedAt());

        return new AnalysisStatusView(
                record.getId(),
                record.getAnalysisStatus(),
                record.getLastErrorMessage(),
                qaCount,
                transcriptVersion,
                qaSourceVersion,
                transcriptStale,
                latestJobSummary);
    }

    public JobAccepted retry(Long interviewId) {
        InterviewRecord record = store.findActiveInterview(interviewId);
        if (record == null) {
            throw new BusinessException(ErrorCode.NOT_FOUND);
        }
        AnalysisStatus targetStatus = switch (record.getAnalysisStatus()) {
            case TRANSCRIBE_FAILED -> AnalysisStatus.TRANSCODING;
            case PROOFREAD_FAILED -> AnalysisStatus.PROOFREADING;
            case EXTRACT_FAILED -> AnalysisStatus.EXTRACTING;
            default -> throw new BusinessException(ErrorCode.INVALID_STATE);
        };
        Long jobId = analysisDispatcher.dispatchRetry(interviewId);
        return new JobAccepted(jobId, targetStatus);
    }

    public StageChanged skipProofread(Long interviewId) {
        return transactionTemplate.execute(status -> {
            InterviewRecord record = store.findActiveInterview(interviewId);
            if (record == null) {
                throw new BusinessException(ErrorCode.NOT_FOUND);
            }
            if (record.getAnalysisStatus() != AnalysisStatus.PROOFREAD_FAILED) {
                throw new BusinessException(ErrorCode.INVALID_STATE);
            }
            boolean transitioned = store.casTransitionInterview(
                    interviewId,
                    AnalysisStatus.PROOFREAD_FAILED,
                    AnalysisStatus.READY_FOR_EXTRACT,
                    null,
                    true);
            if (!transitioned) {
                throw new BusinessException(ErrorCode.INVALID_STATE);
            }
            return new StageChanged(AnalysisStatus.READY_FOR_EXTRACT);
        });
    }

    public JobAccepted extractQa(Long interviewId, boolean confirmedOverwrite) {
        Long jobId = analysisDispatcher.dispatchExtractQa(interviewId, confirmedOverwrite);
        return new JobAccepted(jobId, AnalysisStatus.EXTRACTING);
    }
}
