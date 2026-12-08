package com.interviewreplay.entity.dto;

import com.interviewreplay.common.AnalysisStatus;
import com.interviewreplay.common.InterviewType;
import com.interviewreplay.common.ResultStatus;
import java.time.LocalDateTime;

public record InterviewSummary(
        Long id,
        String company,
        String position,
        String roundName,
        InterviewType interviewType,
        Integer expectedSpeakerCount,
        LocalDateTime interviewTime,
        ResultStatus resultStatus,
        AnalysisStatus analysisStatus,
        String lastErrorMessage,
        Long audioDurationMs,
        int qaCount,
        LocalDateTime createdAt) {
}
