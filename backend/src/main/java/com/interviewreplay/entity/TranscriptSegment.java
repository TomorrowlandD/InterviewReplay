package com.interviewreplay.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.interviewreplay.common.EditSource;
import com.interviewreplay.common.SegmentStatus;
import java.time.LocalDateTime;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
@TableName("transcript_segment")
public class TranscriptSegment {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long interviewId;
    private Integer seqId;
    private Long startMs;
    private Long endMs;
    private String rawSpeakerId;
    private String speakerId;
    private String rawText;
    private String editedText;
    private EditSource editSource;
    private SegmentStatus status;
    private Integer mergedIntoSeqId;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
