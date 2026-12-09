-- V30: 地区欢迎语支持「一条配置挂多校」。
-- 抽出 region_welcome_config_school 子表，回填旧的单校数据，
-- 再移除 region_welcome_config 上的 school_id / school_name 两列与旧唯一键。
-- 全部通过 INFORMATION_SCHEMA 守卫保证幂等：新库（schema.sql 已含子表、无旧列）时各步骤跳过。

CREATE TABLE IF NOT EXISTS region_welcome_config_school (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    config_id BIGINT NOT NULL COMMENT '所属地区欢迎语配置ID',
    school_id VARCHAR(64) NOT NULL COMMENT '学校ID（全局唯一）',
    school_name VARCHAR(128) NOT NULL COMMENT '学校名称（展示用）',
    UNIQUE KEY uk_rwcs_school (school_id),
    INDEX idx_rwcs_config (config_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='地区欢迎语配置↔学校关联';

-- 回填：仅当旧的两列都还在时执行；学校名缺失时退回 school_id，避免违反 NOT NULL。
-- INSERT IGNORE 兜住极端情况下 school_id 重复导致唯一键冲突。
SET @stmt = (SELECT IF(
    (SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'region_welcome_config'
       AND COLUMN_NAME IN ('school_id', 'school_name')) = 2,
    'INSERT IGNORE INTO region_welcome_config_school (config_id, school_id, school_name) '
    'SELECT id, school_id, COALESCE(NULLIF(school_name, ''''), school_id) '
    'FROM region_welcome_config WHERE school_id IS NOT NULL AND school_id <> ''''',
    'SELECT 1'));
PREPARE stmt FROM @stmt; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 删除旧唯一键（含 school_id 的三列唯一键）；新库已无此键则跳过。
SET @stmt = (SELECT IF(
    (SELECT COUNT(*) FROM INFORMATION_SCHEMA.STATISTICS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'region_welcome_config'
       AND INDEX_NAME = 'uk_region_welcome') > 0,
    'ALTER TABLE region_welcome_config DROP INDEX uk_region_welcome',
    'SELECT 1'));
PREPARE stmt FROM @stmt; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 删除旧索引 idx_rwc_school。
SET @stmt = (SELECT IF(
    (SELECT COUNT(*) FROM INFORMATION_SCHEMA.STATISTICS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'region_welcome_config'
       AND INDEX_NAME = 'idx_rwc_school') > 0,
    'ALTER TABLE region_welcome_config DROP INDEX idx_rwc_school',
    'SELECT 1'));
PREPARE stmt FROM @stmt; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 删除 school_name 列（需先于 school_id）。
SET @stmt = (SELECT IF(
    (SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'region_welcome_config'
       AND COLUMN_NAME = 'school_name') > 0,
    'ALTER TABLE region_welcome_config DROP COLUMN school_name',
    'SELECT 1'));
PREPARE stmt FROM @stmt; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 删除 school_id 列。
SET @stmt = (SELECT IF(
    (SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'region_welcome_config'
       AND COLUMN_NAME = 'school_id') > 0,
    'ALTER TABLE region_welcome_config DROP COLUMN school_id',
    'SELECT 1'));
PREPARE stmt FROM @stmt; EXECUTE stmt; DEALLOCATE PREPARE stmt;
