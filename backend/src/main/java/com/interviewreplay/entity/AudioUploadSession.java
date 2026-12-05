package com.interviewreplay.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.interviewreplay.common.UploadSessionStatus;
import java.time.LocalDateTime;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
@TableName("audio_upload_session")
public class AudioUploadSession {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long userId;
    private Long interviewId;
    private String fileName;
    private String contentType;
    private String fileMd5;
    private Long fileSize;
    private Integer partSize;
    private Integer totalParts;
    private String objectKey;
    private String uploadId;
    private UploadSessionStatus status;
    private LocalDateTime expiresAt;
    private LocalDateTime completedAt;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
