package com.interviewreplay.entity.dto;

import com.interviewreplay.common.AnalysisStatus;

public record AnalysisStatusView(
        Long interviewId,
        AnalysisStatus analysisStatus,
        String lastErrorMessage,
        int qaCount,
        int transcriptVersion,
        Integer qaSourceVersion,
        boolean transcriptStale,
        JobSummary latestJob) {
}
