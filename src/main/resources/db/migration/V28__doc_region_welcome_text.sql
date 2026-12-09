-- 文书地区欢迎语：命中文书地区时覆盖加好友欢迎语文案；NULL=沿用现有继承链
SET @stmt = (SELECT IF(
    (SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'doc_region_config'
       AND COLUMN_NAME = 'welcome_text') = 0,
    'ALTER TABLE doc_region_config ADD COLUMN welcome_text VARCHAR(500) NULL COMMENT ''欢迎语，NULL=沿用现有继承链'' AFTER variables',
    'SELECT 1'));
PREPARE stmt FROM @stmt; EXECUTE stmt; DEALLOCATE PREPARE stmt;
