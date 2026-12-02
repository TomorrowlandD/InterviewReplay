package com.interviewreplay.entity.dto;

import com.interviewreplay.common.ResultStatus;
import jakarta.validation.constraints.Size;
import java.time.LocalDateTime;

public record UpdateInterviewRequest(
        @Size(max = 128) String company,
        @Size(max = 128) String position,
        @Size(max = 64) String roundName,
        LocalDateTime interviewTime,
        ResultStatus resultStatus,
        String summaryNotes) {
}
