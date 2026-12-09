package com.interviewreplay.pipeline;

import com.interviewreplay.common.AnalysisStatus;
import com.interviewreplay.common.JobType;

public interface AnalysisDispatcher {
    Long dispatchTranscribeAndProofread(Long interviewId);

    Long dispatchProofreadOnly(Long interviewId);

    Long dispatchExtractQa(Long interviewId, boolean confirmedOverwrite);

    Long dispatchRetry(Long interviewId);

    default void resumeAsrPolling(Long jobId, Long interviewId) {
        // Implemented by dispatchers that support startup ASR polling resumption.
    }

    default void dispatchSummaryJob(Long jobId, Long interviewId) {
        throw new UnsupportedOperationException("dispatchSummaryJob not implemented");
    }

    static AnalysisStatus failedStatusFor(JobType jobType) {
        return switch (jobType) {
            case TRANSCRIBE_AND_PROOFREAD -> AnalysisStatus.TRANSCRIBE_FAILED;
            case PROOFREAD_ONLY -> AnalysisStatus.PROOFREAD_FAILED;
            case EXTRACT_QA -> AnalysisStatus.EXTRACT_FAILED;
            case GENERATE_SUMMARY -> throw new IllegalStateException(
                    "GENERATE_SUMMARY does not map to InterviewRecord.analysisStatus");
        };
    }
}
