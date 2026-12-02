package com.interviewreplay.entity.dto;

import jakarta.validation.constraints.NotNull;

public record ExtractQaRequest(@NotNull Boolean confirmedOverwrite) {
}
