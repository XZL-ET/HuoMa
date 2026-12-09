-- V26: 补齐 agent_alert.last_seen_at / occurrence_count 与合并查询索引
-- 背景：两列自 9dc9258 起只写在 schema.sql；对已存在的表 CREATE TABLE IF NOT EXISTS
-- 不会补列。生产 2026-11-05 用 docs/ops-scripts/2026-11-05-pre-deploy-schema.sql 手工
-- 加过列，其它环境（本地、预发、恢复的旧备份）会报 Unknown column 'last_seen_at'。
-- 通过 INFORMATION_SCHEMA 守卫保证幂等：列/索引已存在时跳过。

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

-- 老行回填：last_seen_at 为空时按 created_at（与 2026-11-05 脚本一致）
UPDATE agent_alert SET last_seen_at = created_at WHERE last_seen_at IS NULL;
