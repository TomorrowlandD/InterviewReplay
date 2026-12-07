-- M2b 存量数据库幂等索引迁移脚本
-- 为 interview_record 表补充内容级去重查询复合索引 idx_user_audio_dedup

SET @idx_exists := (
    SELECT COUNT(*)
    FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA = DATABASE()
      AND TABLE_NAME = 'interview_record'
      AND INDEX_NAME = 'idx_user_audio_dedup'
);

SET @ddl := IF(
    @idx_exists = 0,
    'ALTER TABLE interview_record ADD INDEX idx_user_audio_dedup (user_id, audio_md5, audio_file_size, deleted, id DESC)',
    'SELECT ''idx_user_audio_dedup already exists'' AS migration_status'
);

PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
