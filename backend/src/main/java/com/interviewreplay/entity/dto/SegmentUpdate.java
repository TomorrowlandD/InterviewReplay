package com.interviewreplay.entity.dto;

import com.interviewreplay.common.SegmentStatus;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

public record SegmentUpdate(
        @Positive int seqId,
        @Size(max = 32) String speakerId,
        String editedText,
        SegmentStatus status,
        Integer mergedIntoSeqId) {

    public SegmentUpdate(int seqId, String speakerId, String editedText) {
        this(seqId, speakerId, editedText, null, null);
    }
}
