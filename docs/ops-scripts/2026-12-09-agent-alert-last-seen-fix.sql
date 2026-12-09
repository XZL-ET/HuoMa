-- ============================================================
-- 2026-12-09 agent_alert 缺列修复（适用于无法等待重新部署的环境）
--
-- 背景：实体已读写 last_seen_at / occurrence_count，但两列只在 schema.sql
--       （对已存在表不生效），Flyway 迁移 V26 之前没有补列。
--       生产 2026-11-05 已手工加过；本地/预发/恢复库可能缺失，
--       查询报 Unknown column 'aa1_0.last_seen_at'。
-- 幂等：列/索引已存在时自动跳过，可重复执行。
-- ============================================================

-- 1) 预检：两列是否存在（都查不到才需要执行第 3 步）
SELECT COLUMN_NAME, DATA_TYPE, IS_NULLABLE, COLUMN_DEFAULT
FROM INFORMATION_SCHEMA.COLUMNS
WHERE TABLE_SCHEMA = DATABASE()
  AND TABLE_NAME = 'agent_alert'
  AND COLUMN_NAME IN ('last_seen_at', 'occurrence_count');

-- 2) 备份（在服务器 shell 执行，按实际连接参数替换）
-- mysqldump -h <RDS地址> -u <用户> -p bookstore_qrcode agent_alert \
--   > agent_alert_20261209.sql

-- 3) 加列 + 合并查询索引（守卫幂等）
SET @stmt = (SELECT IF(
    (SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'agent_alert'
       AND COLUMN_NAME = 'last_seen_at') = 0,
    'ALTER TABLE agent_alert ADD COLUMN last_seen_at DATETIME NULL AFTER resolved_at',
    'SELECT 1'));
PREPARE stmt FROM @stmt; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @stmt = (SELECT IF(
    (SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'agent_alert'
       AND COLUMN_NAME = 'occurrence_count') = 0,
    'ALTER TABLE agent_alert ADD COLUMN occurrence_count INT NOT NULL DEFAULT 1 AFTER last_seen_at',
    'SELECT 1'));
PREPARE stmt FROM @stmt; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @stmt = (SELECT IF(
    (SELECT COUNT(*) FROM INFORMATION_SCHEMA.STATISTICS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'agent_alert'
       AND INDEX_NAME = 'idx_type_status_key') = 0,
    'ALTER TABLE agent_alert ADD INDEX idx_type_status_key (alert_type, status, agent_userid, qr_code_id)',
    'SELECT 1'));
PREPARE stmt FROM @stmt; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 4) 回填
UPDATE agent_alert SET last_seen_at = created_at WHERE last_seen_at IS NULL;

-- 5) 校验
SHOW COLUMNS FROM agent_alert LIKE 'last_seen_at';
SHOW COLUMNS FROM agent_alert LIKE 'occurrence_count';
SHOW INDEX FROM agent_alert WHERE Key_name = 'idx_type_status_key';
SELECT COUNT(*) AS null_last_seen FROM agent_alert WHERE last_seen_at IS NULL;
