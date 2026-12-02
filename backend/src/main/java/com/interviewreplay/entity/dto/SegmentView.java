package com.interviewreplay.entity.dto;

import com.interviewreplay.common.EditSource;
import com.interviewreplay.common.SegmentStatus;

public record SegmentView(
        int seqId,
        long startMs,
        long endMs,
        String rawSpeakerId,
        String speakerId,
        String rawText,
        String editedText,
        EditSource editSource,
        SegmentStatus status,
        Integer mergedIntoSeqId) {
}
