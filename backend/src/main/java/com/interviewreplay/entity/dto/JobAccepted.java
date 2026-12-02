package com.interviewreplay.entity.dto;

import com.interviewreplay.common.AnalysisStatus;

public record JobAccepted(Long jobId, AnalysisStatus analysisStatus) {
}
