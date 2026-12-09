ALTER TABLE region_welcome_config
    ADD COLUMN school_id VARCHAR(64) NOT NULL DEFAULT '' COMMENT '学校ID，空=区县通用' AFTER region_district,
    ADD COLUMN school_name VARCHAR(128) NULL COMMENT '学校名称（展示用）' AFTER school_id;

ALTER TABLE region_welcome_config
    DROP INDEX uk_region_welcome,
    ADD CONSTRAINT uk_region_welcome UNIQUE (region_city, region_district, school_id),
    ADD INDEX idx_rwc_school (school_id);
