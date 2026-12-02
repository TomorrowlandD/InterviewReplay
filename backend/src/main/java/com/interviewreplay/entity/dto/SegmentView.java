package com.interviewreplay.entity.dto;

import com.interviewreplay.common.EditSource;

public record SegmentView(
        int seqId,
        long startMs,
        long endMs,
        String rawSpeakerId,
        String speakerId,
        String editedText,
        EditSource editSource) {
}
