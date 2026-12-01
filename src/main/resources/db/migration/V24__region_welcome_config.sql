CREATE TABLE IF NOT EXISTS region_welcome_config (
    id                  BIGINT AUTO_INCREMENT PRIMARY KEY,
    region_city         VARCHAR(50)  NOT NULL COMMENT '城市',
    region_district     VARCHAR(50)  NOT NULL COMMENT '区县',
    welcome_text        VARCHAR(500) COMMENT '覆盖用欢迎语文案',
    mp_appid            VARCHAR(64)  COMMENT '小程序 appid',
    mp_page             VARCHAR(512) COMMENT '小程序落地页',
    mp_title            VARCHAR(64)  COMMENT '小程序卡标题',
    mp_cover_url        VARCHAR(512) COMMENT '封面访问地址',
    mp_cover_key        VARCHAR(512) COMMENT '封面存储键',
    mp_pic_media_id     VARCHAR(512) COMMENT '企微临时素材 media_id',
    mp_media_uploaded_at DATETIME    COMMENT '素材上传时间',
    enabled             BOOLEAN      NOT NULL DEFAULT TRUE COMMENT '启用开关',
    created_at          DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at          DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    CONSTRAINT uk_region_welcome UNIQUE (region_city, region_district),
    INDEX idx_rwc_city (region_city)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='地区欢迎语与小程序卡配置';
