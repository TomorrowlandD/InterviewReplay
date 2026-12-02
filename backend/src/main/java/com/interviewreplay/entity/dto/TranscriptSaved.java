package com.interviewreplay.entity.dto;

public record TranscriptSaved(
        int transcriptVersion,
        Integer qaSourceVersion,
        boolean transcriptStale,
        int updatedCount) {
}
