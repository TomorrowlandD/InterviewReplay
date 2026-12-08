package com.interviewreplay.entity.dto;

import com.interviewreplay.common.InterviewType;
import com.interviewreplay.common.ResultStatus;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.LocalDateTime;

public record CreateInterviewRequest(
        @NotBlank @Size(max = 128) String company,
        @NotBlank @Size(max = 128) String position,
        @NotBlank @Size(max = 64) String roundName,
        @NotNull LocalDateTime interviewTime,
        ResultStatus resultStatus,
        InterviewType interviewType,
        @Min(2) @Max(20) Integer expectedSpeakerCount) {

    public CreateInterviewRequest(
            String company,
            String position,
            String roundName,
            LocalDateTime interviewTime,
            ResultStatus resultStatus) {
        this(company, position, roundName, interviewTime, resultStatus, null, null);
    }
}
