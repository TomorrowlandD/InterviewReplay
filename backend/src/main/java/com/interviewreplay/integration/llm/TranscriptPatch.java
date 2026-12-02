package com.interviewreplay.integration.llm;

public record TranscriptPatch(
        int seqId,
        String speakerId,
        String editedText) {
}
