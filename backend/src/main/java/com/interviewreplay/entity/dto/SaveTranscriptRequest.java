package com.interviewreplay.entity.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import java.util.Map;

public record SaveTranscriptRequest(Map<String, String> speakerMapping, List<@NotNull @Valid SegmentUpdate> updates) {
}
