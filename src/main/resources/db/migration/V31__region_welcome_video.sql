-- V31: 地区欢迎语原生视频气泡，追加视频素材字段（幂等：列已存在则跳过）
SET @stmt = (SELECT IF(
    (SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'region_welcome_config'
       AND COLUMN_NAME = 'video_key') = 0,
    'ALTER TABLE region_welcome_config ADD COLUMN video_key VARCHAR(512) NULL COMMENT ''视频存储键''',
    'SELECT 1'));
PREPARE stmt FROM @stmt; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @stmt = (SELECT IF(
    (SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'region_welcome_config'
       AND COLUMN_NAME = 'video_url') = 0,
    'ALTER TABLE region_welcome_config ADD COLUMN video_url VARCHAR(512) NULL COMMENT ''视频访问地址''',
    'SELECT 1'));
PREPARE stmt FROM @stmt; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @stmt = (SELECT IF(
    (SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'region_welcome_config'
       AND COLUMN_NAME = 'video_media_id') = 0,
    'ALTER TABLE region_welcome_config ADD COLUMN video_media_id VARCHAR(512) NULL COMMENT ''企微临时素材media_id''',
    'SELECT 1'));
PREPARE stmt FROM @stmt; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @stmt = (SELECT IF(
    (SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'region_welcome_config'
       AND COLUMN_NAME = 'video_media_uploaded_at') = 0,
    'ALTER TABLE region_welcome_config ADD COLUMN video_media_uploaded_at DATETIME NULL COMMENT ''视频素材上传时间''',
    'SELECT 1'));
PREPARE stmt FROM @stmt; EXECUTE stmt; DEALLOCATE PREPARE stmt;
