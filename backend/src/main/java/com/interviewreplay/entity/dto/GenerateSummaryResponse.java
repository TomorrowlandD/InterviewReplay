package com.interviewreplay.entity.dto;

import com.interviewreplay.common.SummaryStatus;

public record GenerateSummaryResponse(
        Long jobId,
        SummaryStatus status,
        boolean reused,
        boolean alreadyRunning,
        SmartSummaryView summary) {
}
