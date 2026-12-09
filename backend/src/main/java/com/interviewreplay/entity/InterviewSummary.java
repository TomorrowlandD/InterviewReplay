package com.interviewreplay.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.extension.handlers.JacksonTypeHandler;
import com.interviewreplay.common.SummaryStatus;
import com.interviewreplay.entity.dto.SummaryContent;
import java.time.LocalDateTime;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
@TableName(value = "interview_summary", autoResultMap = true)
public class InterviewSummary {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long interviewId;
    private SummaryStatus status;
    @TableField(typeHandler = JacksonTypeHandler.class)
    private SummaryContent contentJson;
    private Integer sourceTranscriptVersion;
    private String promptVersion;
    private Boolean manuallyModified;
    private Integer summaryVersion;
    private Long activeJobId;
    private String lastErrorMessage;
    private LocalDateTime generatedAt;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
