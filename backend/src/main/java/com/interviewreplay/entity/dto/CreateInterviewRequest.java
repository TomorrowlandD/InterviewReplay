package com.interviewreplay.entity.dto;

import com.interviewreplay.common.ResultStatus;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.LocalDateTime;

public record CreateInterviewRequest(
        @NotBlank @Size(max = 128) String company,
        @NotBlank @Size(max = 128) String position,
        @NotBlank @Size(max = 64) String roundName,
        @NotNull LocalDateTime interviewTime,
        ResultStatus resultStatus) {
}
