package com.interviewreplay.entity.dto;

import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

public record SegmentUpdate(
        @Positive int seqId,
        @Size(max = 32) String speakerId,
        String editedText) {
}
