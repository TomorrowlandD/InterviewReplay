-- 1. 面试场次档案表
CREATE TABLE IF NOT EXISTS interview_record (
    id                      BIGINT PRIMARY KEY AUTO_INCREMENT,
    user_id                 BIGINT       NOT NULL DEFAULT 1 COMMENT '预留多用户隔离，MVP 固定 1',
    company                 VARCHAR(128) NOT NULL COMMENT '公司名称（推免场景：目标院校/院系）',
    position                VARCHAR(128) NOT NULL COMMENT '投递岗位（推免场景：报考专业/研究方向）',
    round_name              VARCHAR(64)  NOT NULL COMMENT '面试轮次，如 一面/二面/HR面（推免场景：夏令营/预推免/导师面/英语口试）',
    interview_type          VARCHAR(32)  NOT NULL DEFAULT 'TECH_JOB' COMMENT '面试场景：TECH_JOB(技术求职) / GRAD_RECOMMENDATION(推免面试)',
    expected_speaker_count  INT          NULL     DEFAULT NULL COMMENT '预期说话人数（NULL 表示 ASR 自动识别；非空范围 2~20）',
    interview_time          DATETIME     NOT NULL COMMENT '面试时间',
    result_status           VARCHAR(32)  NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING/PASSED/FAILED',

    -- 音频与 OSS 信息（仅存 Object Key，播放与 ASR 均动态签发临时 URL）
    original_audio_key      VARCHAR(512) NULL COMMENT '原始录音 OSS Object Key',
    normalized_audio_key    VARCHAR(512) NULL COMMENT '单声道 16kHz 规范化音频 OSS Object Key',
    audio_duration_ms       BIGINT       NULL COMMENT '音频总时长（毫秒）',
    audio_file_size         BIGINT       NULL COMMENT '原始音频字节大小',
    audio_md5               VARCHAR(64)  NULL COMMENT '原始音频整文件 MD5 指纹',

    -- 流水线状态（方案一：半自动）
    analysis_status         VARCHAR(32)  NOT NULL DEFAULT 'PENDING'
                            COMMENT 'PENDING/TRANSCODING/TRANSCRIBING/TRANSCRIBE_FAILED/PROOFREADING/PROOFREAD_FAILED/READY_FOR_EXTRACT/EXTRACTING/EXTRACT_FAILED/COMPLETED',
    last_error_message      VARCHAR(1024) NULL COMMENT '最近一次失败的简明原因',

    -- 说话人映射、版本号与人工资产标记
    speaker_mapping_json    JSON         NULL COMMENT '全局说话人映射，如 {"0":"面试官","1":"候选人"}',
    transcript_version      INT          NOT NULL DEFAULT 0 COMMENT '逐字稿版本号：落库初始化为 1，每次有效保存文本/说话人/角色映射时递增',
    qa_source_version       INT          NULL COMMENT '当前问答列表实际基于的逐字稿版本号（与 transcript_version 不等即展示过期提示）',
    qa_manually_modified    TINYINT(1)   NOT NULL DEFAULT 0 COMMENT '当前问答列表是否经过人工修改（覆盖增/删/改/笔记/参考/标星/掌握状态）',
    qa_count                INT          NOT NULL DEFAULT 0 COMMENT '当前问答总数冗余字段',

    -- 场次宏观总结
    summary_notes           TEXT         NULL COMMENT '整场面试总结与反问记录',

    -- 删除与彻底清理追踪
    deleted                 TINYINT(1)   NOT NULL DEFAULT 0 COMMENT '删除标记：置 1 后立即停止接收在途任务结果',
    cleanup_status          VARCHAR(32)  NOT NULL DEFAULT 'NONE' COMMENT 'NONE/PENDING/COMPLETED/FAILED（彻底清理文本与 OSS 音频状态）',
    deleted_at              DATETIME     NULL COMMENT '删除时间',

    created_at              DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at              DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    INDEX idx_user_time (user_id, interview_time DESC),
    INDEX idx_user_status (user_id, analysis_status),
    INDEX idx_cleanup (deleted, cleanup_status),
    INDEX idx_user_audio_dedup (user_id, audio_md5, audio_file_size, deleted, id DESC)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='面试场次档案表';


-- 2. 异步解析任务记录表（追踪耗时、外部任务 ID、输入版本号、失败重试与 Token 成本）
CREATE TABLE IF NOT EXISTS analysis_job (
    id                        BIGINT PRIMARY KEY AUTO_INCREMENT,
    interview_id              BIGINT       NOT NULL COMMENT '关联 interview_record.id',
    job_type                  VARCHAR(32)  NOT NULL COMMENT 'TRANSCRIBE_AND_PROOFREAD / PROOFREAD_ONLY / EXTRACT_QA / GENERATE_SUMMARY',
    status                    VARCHAR(32)  NOT NULL COMMENT 'QUEUED/RUNNING/SUCCEEDED/FAILED/CANCELLED',
    current_stage             VARCHAR(32)  NULL COMMENT 'TRANSCODING/TRANSCRIBING/PROOFREADING/EXTRACTING/SUMMARIZING',
    external_task_id          VARCHAR(128) NULL COMMENT '第三方异步任务 ID（如百炼 ASR task_id）',
    input_transcript_version  INT          NULL COMMENT '抽题任务启动时读取的逐字稿版本号（用于回写 qa_source_version）',
    prompt_tokens             INT          NULL COMMENT 'LLM 输入 Token 数',
    completion_tokens         INT          NULL COMMENT 'LLM 输出 Token 数',
    error_message             TEXT         NULL COMMENT '失败详情',
    mq_send_status            VARCHAR(16)  NOT NULL DEFAULT 'SENT' COMMENT 'MQ 投递状态：PENDING / SENT / FAILED',
    mq_msg_id                 VARCHAR(128) NULL COMMENT 'RocketMQ 消息 ID',
    mq_send_retry_count       INT          NOT NULL DEFAULT 0 COMMENT '生产端补发次数',
    mq_last_send_at           DATETIME(3)  NULL COMMENT '最近一次尝试投递时间',
    execution_version         INT          NOT NULL DEFAULT 0 COMMENT '执行版本号：每次 CAS 抢占或租约接管递增，防旧消费者脑裂覆盖',
    lease_expire_at           DATETIME(3)  NULL COMMENT 'RUNNING 状态租约过期时间，由心跳定时续期',
    recovery_count            INT          NOT NULL DEFAULT 0 COMMENT '租约超时自动恢复次数（防无限循环）',
    started_at                DATETIME     NULL,
    finished_at               DATETIME     NULL,
    created_at                DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at                DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    INDEX idx_interview_created (interview_id, created_at DESC),
    INDEX idx_status (status),
    INDEX idx_mq_compensate (mq_send_status, status, created_at),
    INDEX idx_status_lease (status, lease_expire_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='异步解析任务记录表';


-- 3. 逐字稿句子表（对应 Spike transcript_indexed.json，保留原稿与修订源）
CREATE TABLE IF NOT EXISTS transcript_segment (
    id                      BIGINT PRIMARY KEY AUTO_INCREMENT,
    interview_id            BIGINT       NOT NULL COMMENT '关联 interview_record.id',
    seq_id                  INT          NOT NULL COMMENT '场次内从 1 开始严格递增的句序号',
    start_ms                BIGINT       NOT NULL COMMENT '句子开始时间（毫秒）',
    end_ms                  BIGINT       NOT NULL COMMENT '句子结束时间（毫秒）',

    raw_speaker_id          VARCHAR(32)  NOT NULL COMMENT 'ASR 原始说话人标识，如 0 / 1',
    speaker_id              VARCHAR(32)  NOT NULL COMMENT '当前生效说话人标识（可被 AI 纠偏或人工单句修改）',
    raw_text                TEXT         NOT NULL COMMENT 'ASR 原始转写底稿（只读保留）',
    edited_text             TEXT         NOT NULL COMMENT '当前展示与使用的文本（经 AI 预校对或人工校对）',
    edit_source             VARCHAR(16)  NOT NULL DEFAULT 'RAW' COMMENT 'RAW / AI / MANUAL（MANUAL 禁止被 AI 覆盖）',
    status                  VARCHAR(16)  NOT NULL DEFAULT 'ACTIVE' COMMENT 'ACTIVE / DELETED / MERGED',
    merged_into_seq_id      INT          NULL COMMENT '当 status=MERGED 时指向合并目标句 seq_id',

    created_at              DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at              DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_interview_seq (interview_id, seq_id),
    INDEX idx_interview_time (interview_id, start_ms),
    INDEX idx_interview_status (interview_id, status, seq_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='逐字稿句子表';


-- 4. 结构化问答复盘表（扁平按序列表 + 个人复盘资产）
CREATE TABLE IF NOT EXISTS interview_qa (
    id                      BIGINT PRIMARY KEY AUTO_INCREMENT,
    interview_id            BIGINT       NOT NULL COMMENT '关联 interview_record.id',
    sort_order              INT          NOT NULL COMMENT '场次内展示排序（按时间顺序递增）',
    category                VARCHAR(32)  NOT NULL COMMENT '自我介绍/项目深挖/基础知识/场景设计/编程算法/反问/其他',
    question                VARCHAR(512) NOT NULL COMMENT '提炼后的面试官提问',
    answer_summary          TEXT         NULL COMMENT '候选人原始回答核心要点',

    -- 时间与逐字稿锚点（手动新增题允许为空）
    start_seq_id            INT          NULL COMMENT '关联逐字稿起始句序号',
    end_seq_id              INT          NULL COMMENT '关联逐字稿结束句序号',
    start_ms                BIGINT       NULL COMMENT '反查得到的起始毫秒时间戳',
    end_ms                  BIGINT       NULL COMMENT '反查得到的结束毫秒时间戳',

    -- 个人复盘资产
    user_notes              TEXT         NULL COMMENT '个人复盘笔记',
    user_reference          TEXT         NULL COMMENT '补充的参考回答、题干或代码片段',
    is_starred              TINYINT(1)   NOT NULL DEFAULT 0 COMMENT '是否标星重点复盘',
    mastery_status          VARCHAR(16)  NOT NULL DEFAULT 'TODO' COMMENT 'TODO(待复盘)/ORGANIZED(已整理)/MASTERED(已掌握)',
    source                  VARCHAR(16)  NOT NULL DEFAULT 'AI' COMMENT 'AI / MANUAL',

    created_at              DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at              DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    INDEX idx_interview_order (interview_id, sort_order),
    INDEX idx_interview_filter (interview_id, mastery_status, is_starred)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='结构化问答复盘表';


-- 5. 大文件分片上传会话表
CREATE TABLE IF NOT EXISTS audio_upload_session (
    id              BIGINT PRIMARY KEY AUTO_INCREMENT,
    user_id         BIGINT       NOT NULL DEFAULT 1 COMMENT '用户 ID（MVP 固定 1）',
    interview_id    BIGINT       NOT NULL COMMENT '关联 interview_record.id',
    file_name       VARCHAR(255) NOT NULL COMMENT '原始文件名',
    content_type    VARCHAR(128) NOT NULL DEFAULT 'application/octet-stream' COMMENT 'MIME 类型',
    file_md5        VARCHAR(64)  NOT NULL COMMENT '整文件 MD5（小写 32 位十六进制）',
    file_size       BIGINT       NOT NULL COMMENT '原始文件总字节数',
    part_size       INT          NOT NULL COMMENT '固定分片大小（字节，默认 5242880）',
    total_parts     INT          NOT NULL COMMENT '预期总分片数',
    object_key      VARCHAR(512) NOT NULL COMMENT 'OSS 目标 Object Key',
    upload_id       VARCHAR(128) NOT NULL COMMENT 'OSS Multipart UploadId',
    status          VARCHAR(32)  NOT NULL DEFAULT 'UPLOADING'
                    COMMENT 'UPLOADING / COMPLETING / COMPLETED / ABORTED / EXPIRED',
    active_flag     TINYINT      GENERATED ALWAYS AS (IF(status IN ('UPLOADING', 'COMPLETING'), 1, NULL)) STORED
                    COMMENT '活跃态标识：仅 UPLOADING/COMPLETING 为 1，其余为 NULL，用于约束同档案单活跃会话',
    expires_at      DATETIME     NOT NULL COMMENT '会话过期时间（默认创建后 24 小时）',
    completed_at    DATETIME     NULL COMMENT '合并完成时间',
    created_at      DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at      DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_upload_id (upload_id),
    UNIQUE KEY uk_active_interview (interview_id, active_flag),
    INDEX idx_interview_status (interview_id, status),
    INDEX idx_expires_status (status, expires_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='大文件分片上传会话表';


-- 6. 智能摘要表（独立状态机与版本控制，与主流水线及 summary_notes 完全解耦）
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
