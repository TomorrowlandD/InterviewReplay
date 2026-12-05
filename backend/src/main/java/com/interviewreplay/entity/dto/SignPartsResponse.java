package com.interviewreplay.entity.dto;

import java.time.OffsetDateTime;
import java.util.List;

public record SignPartsResponse(OffsetDateTime expiresAt, List<SignedPartUrl> urls) {
}
