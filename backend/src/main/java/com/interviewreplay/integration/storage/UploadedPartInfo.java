package com.interviewreplay.integration.storage;

public record UploadedPartInfo(int partNumber, long size, String eTag) {
}
