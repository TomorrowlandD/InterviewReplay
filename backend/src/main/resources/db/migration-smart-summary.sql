-- 智能摘要模块（V1）存量库幂等迁移脚本
-- 执行时机：升级新版本前或停机维护窗口执行；可重复安全执行。

CREATE TABLE IF NOT EXISTS interview_summary (
    id                        BIGINT PRIMARY KEY AUTO_INCREMENT,
    interview_id              BIGINT        NOT NULL COMMENT '关联 interview_record.id（场次内唯一）',
    status                    VARCHAR(32)   NOT NULL DEFAULT 'NOT_GENERATED'
                              COMMENT 'NOT_GENERATED / GENERATING / READY / FAILED',
    content_json              JSON          NULL     COMMENT '当前生效的结构化摘要 JSON（重新生成期间保留旧值）',
    source_transcript_version INT           NULL     COMMENT '当前 content_json 基于的逐字稿版本号（与 transcript_version 不等即过期）',
    prompt_version            VARCHAR(32)   NULL     COMMENT '当前 content_json 对应的 Prompt 版本号，如 v1',
    manually_modified         TINYINT(1)    NOT NULL DEFAULT 0 COMMENT '当前摘要是否经过人工编辑或单条删除',
    summary_version           INT           NOT NULL DEFAULT 0 COMMENT '内容乐观锁版本号：每次落库新摘要或人工编辑递增 1',
    active_job_id             BIGINT        NULL     COMMENT '当前在途的 GENERATE_SUMMARY 任务 ID（终结时清 NULL）',
    last_error_message        VARCHAR(1024) NULL     COMMENT '最近一次生成失败的简明原因',
    generated_at              DATETIME      NULL     COMMENT '最近一次成功生成时间',
    created_at                DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at                DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_interview_id (interview_id),
    INDEX idx_status (status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='面试智能摘要表';
