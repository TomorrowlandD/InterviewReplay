package com.interviewreplay.entity.dto;

import com.interviewreplay.common.JobStage;
import com.interviewreplay.common.JobStatus;
import com.interviewreplay.common.JobType;
import java.time.LocalDateTime;

public record JobSummary(
        Long id,
        JobType jobType,
        JobStatus status,
        JobStage currentStage,
        String errorMessage,
        LocalDateTime startedAt,
        LocalDateTime finishedAt) {
}
