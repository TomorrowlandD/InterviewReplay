package com.interviewreplay.integration.storage;

import java.io.InputStream;
import java.nio.file.Path;
import java.time.Duration;

public interface AudioStorageService {
    void upload(String objectKey, InputStream inputStream, long contentLength, String contentType);

    Path downloadToTempFile(String objectKey, String suffix);

    PresignedUrlResult generatePresignedUrl(String objectKey, Duration ttl);

    void deleteIfExists(String objectKey);
}
