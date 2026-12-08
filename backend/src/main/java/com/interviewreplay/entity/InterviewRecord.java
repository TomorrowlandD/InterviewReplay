package com.interviewreplay.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.extension.handlers.JacksonTypeHandler;
import com.interviewreplay.common.AnalysisStatus;
import com.interviewreplay.common.CleanupStatus;
import com.interviewreplay.common.InterviewType;
import com.interviewreplay.common.ResultStatus;
import java.time.LocalDateTime;
import java.util.Map;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
@TableName(value = "interview_record", autoResultMap = true)
public class InterviewRecord {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long userId;
    private String company;
    private String position;
    private String roundName;
    private InterviewType interviewType;
    private Integer expectedSpeakerCount;
    private LocalDateTime interviewTime;
    private ResultStatus resultStatus;
    private String originalAudioKey;
    private String normalizedAudioKey;
    private Long audioDurationMs;
    private Long audioFileSize;
    private String audioMd5;
    private AnalysisStatus analysisStatus;
    private String lastErrorMessage;
    @TableField(typeHandler = JacksonTypeHandler.class)
    private Map<String, String> speakerMappingJson;
    private Integer transcriptVersion;
    private Integer qaSourceVersion;
    private Boolean qaManuallyModified;
    private Integer qaCount;
    private String summaryNotes;
    private Boolean deleted;
    private CleanupStatus cleanupStatus;
    private LocalDateTime deletedAt;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
