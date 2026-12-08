package com.interviewreplay.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.interviewreplay.common.JobStage;
import com.interviewreplay.common.JobStatus;
import com.interviewreplay.common.JobType;
import com.interviewreplay.common.MqSendStatus;
import java.time.LocalDateTime;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
@TableName("analysis_job")
public class AnalysisJob {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long interviewId;
    private JobType jobType;
    private JobStatus status;
    private JobStage currentStage;
    private String externalTaskId;
    private Integer inputTranscriptVersion;
    private Integer promptTokens;
    private Integer completionTokens;
    private String errorMessage;
    private MqSendStatus mqSendStatus;
    private String mqMsgId;
    private Integer mqSendRetryCount;
    private LocalDateTime mqLastSendAt;
    private Integer executionVersion;
    private LocalDateTime leaseExpireAt;
    private Integer recoveryCount;
    private LocalDateTime startedAt;
    private LocalDateTime finishedAt;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
