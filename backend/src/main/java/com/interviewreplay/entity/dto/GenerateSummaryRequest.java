package com.interviewreplay.entity.dto;

public record GenerateSummaryRequest(
        Boolean forceRegenerate,
        Boolean confirmedOverwrite,
        Integer expectedSummaryVersion) {

    public boolean isForceRegenerate() {
        return Boolean.TRUE.equals(forceRegenerate);
    }

    public boolean isConfirmedOverwrite() {
        return Boolean.TRUE.equals(confirmedOverwrite);
    }
}
