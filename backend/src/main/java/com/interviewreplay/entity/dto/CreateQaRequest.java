package com.interviewreplay.entity.dto;

import com.interviewreplay.common.MasteryStatus;
import com.interviewreplay.common.QaCategory;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

public record CreateQaRequest(
        @NotNull QaCategory category,
        @NotBlank @Size(max = 512) String question,
        String answerSummary,
        @Positive Integer startSeqId,
        @Positive Integer endSeqId,
        String userNotes,
        String userReference,
        Boolean isStarred,
        MasteryStatus masteryStatus) {
}
