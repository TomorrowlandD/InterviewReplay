package com.interviewreplay.entity.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

public record MultipartInitRequest(
        @NotBlank String fileName,
        @NotNull Long fileSize,
        @NotBlank String fileMd5,
        String contentType) {
}
