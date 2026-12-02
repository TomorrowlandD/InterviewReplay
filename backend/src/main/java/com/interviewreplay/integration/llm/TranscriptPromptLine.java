package com.interviewreplay.integration.llm;

public record TranscriptPromptLine(
        int seqId,
        String speakerId,
        String text) {
}
