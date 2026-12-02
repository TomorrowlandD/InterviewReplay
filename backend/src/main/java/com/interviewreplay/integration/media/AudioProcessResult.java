package com.interviewreplay.integration.media;

import java.nio.file.Path;

public record AudioProcessResult(
        Path outputFile,
        long durationMs,
        int originalChannels,
        boolean transcoded) {
}
