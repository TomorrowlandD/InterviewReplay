package com.interviewreplay.entity.dto;

import com.interviewreplay.common.MasteryStatus;
import com.interviewreplay.common.QaCategory;
import jakarta.validation.constraints.Size;

public record UpdateQaRequest(
        QaCategory category,
        @Size(max = 512) String question,
        String answerSummary,
        String userNotes,
        String userReference,
        Boolean isStarred,
        MasteryStatus masteryStatus,
        Integer sortOrder) {
}
