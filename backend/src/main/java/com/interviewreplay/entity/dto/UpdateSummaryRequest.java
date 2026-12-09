package com.interviewreplay.entity.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.List;

public record UpdateSummaryRequest(
        @NotNull Integer expectedSummaryVersion,
        String overview,
        @Valid List<ChapterEdit> chapters,
        List<String> deletedFollowUpIds) {

    public record ChapterEdit(
            @NotBlank String id,
            @NotBlank String title,
            @NotBlank String summary) {
    }
}
