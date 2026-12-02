package com.interviewreplay.integration.media;

import java.nio.file.Path;

public interface AudioPreprocessor {
    AudioProcessResult normalizeToMono16kMp3(Path inputFile);
}
