-- V29: 地区欢迎语加学校作用域（school_id / school_name + 三列唯一键 + 索引）
-- 通过 INFORMATION_SCHEMA 守卫保证幂等：列/索引已存在（如先跑过 schema.sql 建库、
-- 或 DR 恢复已有这些对象）时跳过，避免 Duplicate column / Duplicate key 中断启动。

SET @stmt = (SELECT IF(
    (SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'region_welcome_config'
       AND COLUMN_NAME = 'school_id') = 0,
    'ALTER TABLE region_welcome_config ADD COLUMN school_id VARCHAR(64) NOT NULL DEFAULT '''' COMMENT ''学校ID，空=区县通用'' AFTER region_district',
    'SELECT 1'));
PREPARE stmt FROM @stmt; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @stmt = (SELECT IF(
    (SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'region_welcome_config'
       AND COLUMN_NAME = 'school_name') = 0,
    'ALTER TABLE region_welcome_config ADD COLUMN school_name VARCHAR(128) NULL COMMENT ''学校名称（展示用）'' AFTER school_id',
    'SELECT 1'));
PREPARE stmt FROM @stmt; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 唯一键：先删同名旧键（无论 2 列仍是旧形态、或新库已是 3 列），再按 3 列重建，保证升级/新库都正确
SET @stmt = (SELECT IF(
    (SELECT COUNT(*) FROM INFORMATION_SCHEMA.STATISTICS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'region_welcome_config'
       AND INDEX_NAME = 'uk_region_welcome') > 0,
    'ALTER TABLE region_welcome_config DROP INDEX uk_region_welcome',
    'SELECT 1'));
PREPARE stmt FROM @stmt; EXECUTE stmt; DEALLOCATE PREPARE stmt;

ALTER TABLE region_welcome_config
    ADD CONSTRAINT uk_region_welcome UNIQUE (region_city, region_district, school_id);

SET @stmt = (SELECT IF(
    (SELECT COUNT(*) FROM INFORMATION_SCHEMA.STATISTICS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'region_welcome_config'
       AND INDEX_NAME = 'idx_rwc_school') = 0,
    'ALTER TABLE region_welcome_config ADD INDEX idx_rwc_school (school_id)',
    'SELECT 1'));
PREPARE stmt FROM @stmt; EXECUTE stmt; DEALLOCATE PREPARE stmt;
