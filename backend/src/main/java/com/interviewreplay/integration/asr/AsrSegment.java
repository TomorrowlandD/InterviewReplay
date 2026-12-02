package com.interviewreplay.integration.asr;

public record AsrSegment(
        int seqId,
        String speakerId,
        long startMs,
        long endMs,
        String text) {
}
