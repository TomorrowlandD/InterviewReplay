package com.interviewreplay.integration.storage;

import java.io.InputStream;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

public interface AudioStorageService {
    void upload(String objectKey, InputStream inputStream, long contentLength, String contentType);

    Path downloadToTempFile(String objectKey, String suffix);

    PresignedUrlResult generatePresignedUrl(String objectKey, Duration ttl);

    void deleteIfExists(String objectKey);

    String initiateMultipartUpload(String objectKey, String contentType);

    PresignedUrlResult generatePresignedPartUploadUrl(
            String objectKey, String uploadId, int partNumber, Duration ttl);

    List<UploadedPartInfo> listUploadedParts(String objectKey, String uploadId);

    void completeMultipartUpload(String objectKey, String uploadId, List<UploadedPartInfo> parts);

    void abortMultipartUpload(String objectKey, String uploadId);

    boolean doesObjectExist(String objectKey);

    void copyObject(String sourceKey, String destinationKey);
}
