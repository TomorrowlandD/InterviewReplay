-- M4 存量数据库幂等迁移脚本
-- 为 analysis_job 表补充租约防脑裂字段（execution_version、lease_expire_at、recovery_count）及巡检索引 idx_status_lease

-- 1. execution_version
SET @col_exists := (
    SELECT COUNT(*)
    FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE()
      AND TABLE_NAME = 'analysis_job'
      AND COLUMN_NAME = 'execution_version'
);
SET @ddl := IF(
    @col_exists = 0,
    'ALTER TABLE analysis_job ADD COLUMN execution_version INT NOT NULL DEFAULT 0 COMMENT ''执行版本号：每次 CAS 抢占或租约接管递增，防旧消费者脑裂覆盖'' AFTER mq_last_send_at',
    'SELECT ''execution_version already exists'' AS migration_status'
);
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 2. lease_expire_at
SET @col_exists := (
    SELECT COUNT(*)
    FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE()
      AND TABLE_NAME = 'analysis_job'
      AND COLUMN_NAME = 'lease_expire_at'
);
SET @ddl := IF(
    @col_exists = 0,
    'ALTER TABLE analysis_job ADD COLUMN lease_expire_at DATETIME(3) NULL COMMENT ''RUNNING 状态租约过期时间，由心跳定时续期'' AFTER execution_version',
    'SELECT ''lease_expire_at already exists'' AS migration_status'
);
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 3. recovery_count
SET @col_exists := (
    SELECT COUNT(*)
    FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE()
      AND TABLE_NAME = 'analysis_job'
      AND COLUMN_NAME = 'recovery_count'
);
SET @ddl := IF(
    @col_exists = 0,
    'ALTER TABLE analysis_job ADD COLUMN recovery_count INT NOT NULL DEFAULT 0 COMMENT ''租约超时自动恢复次数（防无限循环）'' AFTER lease_expire_at',
    'SELECT ''recovery_count already exists'' AS migration_status'
);
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 4. idx_status_lease
SET @idx_exists := (
    SELECT COUNT(*)
    FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA = DATABASE()
      AND TABLE_NAME = 'analysis_job'
      AND INDEX_NAME = 'idx_status_lease'
);
SET @ddl := IF(
    @idx_exists = 0,
    'ALTER TABLE analysis_job ADD INDEX idx_status_lease (status, lease_expire_at)',
    'SELECT ''idx_status_lease already exists'' AS migration_status'
);
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
