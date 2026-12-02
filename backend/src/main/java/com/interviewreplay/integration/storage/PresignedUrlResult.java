package com.interviewreplay.integration.storage;

import java.time.OffsetDateTime;

public record PresignedUrlResult(String url, OffsetDateTime expiresAt) {
}
