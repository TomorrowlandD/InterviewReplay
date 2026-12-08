-- 多场景面试适配存量数据库幂等可恢复迁移脚本
-- 1. interview_record 新增 interview_type 与 expected_speaker_count（哨兵默认值 -1）
-- 2. 无条件将历史待回填行（-1）按真实状态回填为 2（已有逐字稿或活跃在途 external_task_id）或 NULL（未触发 ASR）
-- 3. 将 expected_speaker_count 默认值收口为 NULL（自动识别）

-- Step A1: interview_type
SET @col_exists := (
    SELECT COUNT(*)
    FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE()
      AND TABLE_NAME = 'interview_record'
      AND COLUMN_NAME = 'interview_type'
);
SET @ddl := IF(
    @col_exists = 0,
    'ALTER TABLE interview_record ADD COLUMN interview_type VARCHAR(32) NOT NULL DEFAULT ''TECH_JOB'' COMMENT ''面试场景：TECH_JOB(技术求职) / GRAD_RECOMMENDATION(推免面试)'' AFTER round_name',
    'SELECT ''interview_type already exists'' AS migration_status'
);
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- Step A2: expected_speaker_count（首次加列时使用哨兵默认值 -1 原子标记全部存量历史行）
SET @col_exists := (
    SELECT COUNT(*)
    FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE()
      AND TABLE_NAME = 'interview_record'
      AND COLUMN_NAME = 'expected_speaker_count'
);
SET @ddl := IF(
    @col_exists = 0,
    'ALTER TABLE interview_record ADD COLUMN expected_speaker_count INT NULL DEFAULT -1 COMMENT ''预期说话人数（NULL 表示 ASR 自动识别；非空范围 2~20）'' AFTER interview_type',
    'SELECT ''expected_speaker_count already exists'' AS migration_status'
);
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- Step B1: 无条件幂等回填已有逐字稿、已进入转写及后续阶段、或存在活跃在途 external_task_id 的历史行 -> 2
UPDATE interview_record r
SET r.expected_speaker_count = 2
WHERE r.expected_speaker_count = -1
  AND (
    r.transcript_version >= 1
    OR r.analysis_status IN (
        'TRANSCRIBING',
        'PROOFREADING',
        'PROOFREAD_FAILED',
        'READY_FOR_EXTRACT',
        'EXTRACTING',
        'EXTRACT_FAILED',
        'COMPLETED'
    )
    OR EXISTS (
        SELECT 1
        FROM analysis_job j
        WHERE j.interview_id = r.id
          AND j.status IN ('QUEUED', 'RUNNING')
          AND j.external_task_id IS NOT NULL
          AND j.external_task_id <> ''
    )
  );

-- Step B2: 其余尚未触发 ASR 的历史待回填行（-1）统一置为 NULL（自动识别）
UPDATE interview_record
SET expected_speaker_count = NULL
WHERE expected_speaker_count = -1;

-- Step C: 将 expected_speaker_count 列默认值收口为 NULL
ALTER TABLE interview_record
    ALTER COLUMN expected_speaker_count SET DEFAULT NULL;
