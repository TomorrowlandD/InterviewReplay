package com.interviewreplay.entity.dto;

import com.interviewreplay.integration.storage.UploadedPartInfo;
import java.time.OffsetDateTime;
import java.util.List;

public record MultipartInitResponse(
        String uploadId,
        String objectKey,
        int partSize,
        int totalParts,
        boolean resumed,
        OffsetDateTime expiresAt,
        List<UploadedPartInfo> uploadedParts) {
}
