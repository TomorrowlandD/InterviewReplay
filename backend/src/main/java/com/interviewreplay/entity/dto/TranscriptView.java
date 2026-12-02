package com.interviewreplay.entity.dto;

import java.util.List;
import java.util.Map;

public record TranscriptView(
        Map<String, String> speakerMapping,
        int transcriptVersion,
        Integer qaSourceVersion,
        boolean transcriptStale,
        List<SegmentView> segments) {
}
