package com.interviewreplay.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.interviewreplay.common.MasteryStatus;
import com.interviewreplay.common.QaCategory;
import com.interviewreplay.common.QaSource;
import java.time.LocalDateTime;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
@TableName("interview_qa")
public class InterviewQa {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long interviewId;
    private Integer sortOrder;
    private QaCategory category;
    private String question;
    private String answerSummary;
    private Integer startSeqId;
    private Integer endSeqId;
    private Long startMs;
    private Long endMs;
    private String userNotes;
    private String userReference;
    private Boolean isStarred;
    private MasteryStatus masteryStatus;
    private QaSource source;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
