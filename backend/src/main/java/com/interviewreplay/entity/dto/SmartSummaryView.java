package com.interviewreplay.entity.dto;

import com.interviewreplay.common.SummaryStatus;
import java.time.LocalDateTime;

public record SmartSummaryView(
        Long interviewId,
        SummaryStatus status,
        boolean hasContent,
        SummaryContent content,
        int transcriptVersion,
        Integer sourceTranscriptVersion,
        boolean summaryStale,
        String promptVersion,
        boolean manuallyModified,
        int summaryVersion,
        Long activeJobId,
        String lastErrorMessage,
        LocalDateTime generatedAt,
        LocalDateTime updatedAt) {
}
