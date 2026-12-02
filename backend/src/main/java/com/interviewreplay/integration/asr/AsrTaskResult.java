package com.interviewreplay.integration.asr;

import java.util.List;

public record AsrTaskResult(
        AsrTaskStatus status,
        List<AsrSegment> segments,
        String errorMessage) {
}
