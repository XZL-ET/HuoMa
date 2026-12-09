-- 数据库初始化脚本
-- ============================================
-- XX书店 · 企业微信活码管理平台 数据库建表
-- ============================================

-- qr_code：活码
-- 活码表
CREATE TABLE IF NOT EXISTS qr_code (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    school_name VARCHAR(100) NOT NULL COMMENT '学校名称',
    school_id VARCHAR(50) NOT NULL UNIQUE COMMENT '学校唯一标识（写入企微state）',
    region_city VARCHAR(50) NOT NULL COMMENT '市',
    region_district VARCHAR(50) NOT NULL COMMENT '区',
    qr_config_id VARCHAR(100) COMMENT '企微联系我配置ID',
    qr_url VARCHAR(500) COMMENT '二维码链接',
    qr_image_path VARCHAR(500) COMMENT '二维码图片路径',
    style_config JSON COMMENT '样式配置 {logo,theme,text,font_size}',
    welcome_config JSON COMMENT '欢迎语配置',
    status ENUM('active','paused','full','no_agent') NOT NULL DEFAULT 'active',        -- active 正常 / paused 暂停 / full 已满 / no_agent 无可用员工
    rotate_mode ENUM('auto','manual') NOT NULL DEFAULT 'auto',                           -- auto 自动轮转 / manual 手动指定
    warn_ratio INT DEFAULT 80 COMMENT '预警阈值%',
    urgent_ratio INT DEFAULT 95 COMMENT '紧急阈值%',
    create_mode ENUM('manual','batch_import') NOT NULL DEFAULT 'manual',
    remark VARCHAR(500) COMMENT '备注',
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    INDEX idx_school_id (school_id),
    INDEX idx_region (region_city, region_district),
    INDEX idx_status (status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='活码表';

-- qr_code 新增字段（全局员工池重构）
-- 使用动态 SQL 检查 INFORMATION_SCHEMA 兼容旧版 MySQL（<8.0.29 不支持 ADD COLUMN IF NOT EXISTS）
SET @stmt = (SELECT IF(
    (SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'qr_code' AND COLUMN_NAME = 'transfer_target_userid') = 0,
    'ALTER TABLE qr_code ADD COLUMN transfer_target_userid VARCHAR(100) COMMENT ''在职继承目标员工''',
    'SELECT 1'));
PREPARE stmt FROM @stmt; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @stmt = (SELECT IF(
    (SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'qr_code' AND COLUMN_NAME = 'initial_agent_count') = 0,
    'ALTER TABLE qr_code ADD COLUMN initial_agent_count INT DEFAULT 1 COMMENT ''活码创建时初始上码人数''',
    'SELECT 1'));
PREPARE stmt FROM @stmt; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @stmt = (SELECT IF(
    (SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'qr_code' AND COLUMN_NAME = 'custom_tags') = 0,
    'ALTER TABLE qr_code ADD COLUMN custom_tags VARCHAR(500) COMMENT ''客户扫码后自动打标的自定义标签''',
    'SELECT 1'));
PREPARE stmt FROM @stmt; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @stmt = (SELECT IF(
    (SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'qr_code' AND COLUMN_NAME = 'student_count') = 0,
    'ALTER TABLE qr_code ADD COLUMN student_count INT COMMENT ''学校学生人数，自动计算接待员数量''',
    'SELECT 1'));
PREPARE stmt FROM @stmt; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- agent：员工
-- 员工表
CREATE TABLE IF NOT EXISTS agent (
    userid VARCHAR(100) PRIMARY KEY COMMENT '企微UserID',
    name VARCHAR(100) NOT NULL COMMENT '姓名',
    mobile VARCHAR(20) COMMENT '手机',
    department VARCHAR(200) COMMENT '部门',
    role ENUM('receptionist','service','dual') NOT NULL DEFAULT 'receptionist',          -- receptionist 接待员 / service 服务老师 / dual 双重角色
    daily_total_cap INT NOT NULL DEFAULT 500 COMMENT '全日总上限',
    daily_total_used INT NOT NULL DEFAULT 0 COMMENT '今日已添加（Redis同步）',
    overall_status ENUM('normal','warning','blocked','melted') NOT NULL DEFAULT 'normal',  -- normal 正常 / warning 预警 / blocked 已拦截 / melted 已熔断
    status_reason JSON COMMENT '当前异常原因汇总',
    total_added INT NOT NULL DEFAULT 0 COMMENT '历史总添加',
    total_deleted INT NOT NULL DEFAULT 0 COMMENT '历史被删',
    melted_count_24h INT NOT NULL DEFAULT 0 COMMENT '24h内熔断次数',
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    INDEX idx_status (overall_status),
    INDEX idx_role (role)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='员工表';

-- employee：企微员工通讯录
-- 定时从企微API全量同步，用于活码创建页员工选择器
CREATE TABLE IF NOT EXISTS employee (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    userid VARCHAR(100) NOT NULL UNIQUE COMMENT '企微UserID',
    name VARCHAR(100) NOT NULL COMMENT '员工姓名',
    department VARCHAR(500) COMMENT '所属部门ID列表(JSON数组)',
    active TINYINT(1) NOT NULL DEFAULT 1 COMMENT '是否在职',
    last_sync_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '最近同步时间',
    INDEX idx_active (active),
    INDEX idx_name (name)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='企微员工通讯录';

-- employee 新增字段（企微侧状态，Layer1 主动过滤不可用员工）
SET @stmt = (SELECT IF(
    (SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'employee' AND COLUMN_NAME = 'wechat_status') = 0,
    'ALTER TABLE employee ADD COLUMN wechat_status INT COMMENT ''企微侧状态: 1=已激活 2=禁用 4=未激活 5=已离职''',
    'SELECT 1'));
PREPARE stmt FROM @stmt; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- qr_agent：活码-员工关联
-- 活码-员工关联表
CREATE TABLE IF NOT EXISTS qr_agent (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    qr_code_id BIGINT NOT NULL COMMENT '活码ID',
    agent_userid VARCHAR(100) NOT NULL COMMENT '员工企微UserID',
    role ENUM('receptionist','service','dual') NOT NULL DEFAULT 'receptionist',
    daily_max INT NOT NULL DEFAULT 150 COMMENT '该活码下日添加上限',
    daily_current INT NOT NULL DEFAULT 0 COMMENT '今日已添加（Redis实时）',
    service_daily_max INT COMMENT '服务老师每日接手继承上限',
    sort_order INT NOT NULL DEFAULT 0 COMMENT '分配优先级',
    status ENUM('active','full','removed','blocked') NOT NULL DEFAULT 'active',
    replaced_by VARCHAR(100) COMMENT '被谁替换',
    is_temporary TINYINT(1) NOT NULL DEFAULT 0 COMMENT '是否临时顶替接待员（服务老师唯一成员下码前补入，次日释放）',
    is_fallback TINYINT(1) NOT NULL DEFAULT 0 COMMENT '是否失联替补提拔的 dual',
    last_reset_at DATETIME COMMENT '上次清零时间',
    bind_target JSON COMMENT '服务老师继承目标配置',
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    FOREIGN KEY (qr_code_id) REFERENCES qr_code(id) ON DELETE CASCADE,
    FOREIGN KEY (agent_userid) REFERENCES agent(userid),
    UNIQUE INDEX uq_qr_agent_unique (qr_code_id, agent_userid),
    INDEX idx_status (status),
    INDEX idx_agent_userid (agent_userid)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='活码-员工关联表';

-- global_agent_pool：全局员工池
CREATE TABLE IF NOT EXISTS global_agent_pool (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    agent_userid VARCHAR(100) NOT NULL UNIQUE COMMENT '企微员工UserID',
    daily_max INT NOT NULL DEFAULT 150 COMMENT '全局日接待上限',
    daily_current INT NOT NULL DEFAULT 0 COMMENT '今日已接待（所有活码合计）',
    sort_order INT NOT NULL DEFAULT 0 COMMENT '分配优先级，越小越先被分配',
    status VARCHAR(20) NOT NULL DEFAULT 'standby' COMMENT 'standby/full/blocked',
    last_reset_at DATETIME COMMENT '上次日重置时间',
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    FOREIGN KEY (agent_userid) REFERENCES agent(userid),
    INDEX idx_status (status),
    INDEX idx_sort (sort_order)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='全局员工池';

-- pool_allowed_department：全局员工池部门准入白名单
CREATE TABLE IF NOT EXISTS pool_allowed_department (
    dept_id     BIGINT       NOT NULL PRIMARY KEY COMMENT '企微部门ID',
    dept_name   VARCHAR(100) NOT NULL COMMENT '部门名称快照（展示与审计用）',
    created_by  VARCHAR(100) COMMENT '创建人',
    created_at  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    INDEX idx_allowed_dept_name (dept_name)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='全局员工池允许入池的企微部门';

-- customer：客户
-- 客户表
CREATE TABLE IF NOT EXISTS customer (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    external_userid VARCHAR(100) NOT NULL UNIQUE COMMENT '企微外部联系人ID',
    name VARCHAR(200) COMMENT '昵称',
    avatar VARCHAR(500) COMMENT '头像',
    type TINYINT NOT NULL DEFAULT 1 COMMENT '1微信 2企业微信',                              -- 客户来源类型
    unionid VARCHAR(100) COMMENT '微信UnionID',
    added_agent VARCHAR(100) COMMENT '首次接待员UserID',
    current_agent VARCHAR(100) COMMENT '当前归属服务老师UserID',
    source_qr_id BIGINT COMMENT '来源活码ID',
    school_id VARCHAR(50) COMMENT '学校ID（冗余）',
    status ENUM('active','deleted') NOT NULL DEFAULT 'active',
    add_time DATETIME COMMENT '添加时间',
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    INDEX idx_external_userid (external_userid),
    INDEX idx_source_qr (source_qr_id),
    INDEX idx_current_agent (current_agent),
    INDEX idx_school (school_id),
    INDEX idx_add_time (add_time)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='客户表';

-- tag：标签
-- 标签表
CREATE TABLE IF NOT EXISTS tag (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    name VARCHAR(100) NOT NULL COMMENT '标签名',
    type ENUM('system','form','manual') NOT NULL DEFAULT 'manual',    -- system 系统自动 / form 表单收集 / manual 手动创建
    parent_id BIGINT COMMENT '父标签ID',
    group_keyword VARCHAR(100) NOT NULL DEFAULT '' COMMENT '企微标签组关键词（市州/县区/学校-xxx）',
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    FOREIGN KEY (parent_id) REFERENCES tag(id),
    INDEX idx_type (type),
    UNIQUE INDEX uk_tag_name_group (name, group_keyword)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='标签表';

-- tag 新增字段（企微标签同步）
SET @stmt = (SELECT IF(
    (SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'tag' AND COLUMN_NAME = 'wecom_tag_id') = 0,
    'ALTER TABLE tag ADD COLUMN wecom_tag_id VARCHAR(50) COMMENT ''企业微信标签ID''',
    'SELECT 1'));
PREPARE stmt FROM @stmt; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- tag 新增字段（group_keyword — 支持同名标签在不同企微组）
SET @stmt = (SELECT IF(
    (SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'tag' AND COLUMN_NAME = 'group_keyword') = 0,
    'ALTER TABLE tag ADD COLUMN group_keyword VARCHAR(100) NOT NULL DEFAULT ''''',
    'SELECT 1'));
PREPARE stmt FROM @stmt; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- tag (name, group_keyword) 复合唯一约束（idempotent）
-- 先删旧的 uk_tag_name（如果还存在），再建新的 uk_tag_name_group
SET @stmt = (SELECT IF(
    (SELECT COUNT(*) FROM INFORMATION_SCHEMA.STATISTICS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'tag' AND INDEX_NAME = 'uk_tag_name') > 0,
    'ALTER TABLE tag DROP INDEX uk_tag_name',
    'SELECT 1'));
PREPARE stmt FROM @stmt; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @stmt = (SELECT IF(
    (SELECT COUNT(*) FROM INFORMATION_SCHEMA.STATISTICS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'tag' AND INDEX_NAME = 'uk_tag_name_group') = 0,
    'ALTER TABLE tag ADD UNIQUE INDEX uk_tag_name_group (name, group_keyword)',
    'SELECT 1'));
PREPARE stmt FROM @stmt; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- customer_tag：客户标签关联
-- 客户-标签关联
CREATE TABLE IF NOT EXISTS customer_tag (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    customer_id BIGINT NOT NULL,
    tag_id BIGINT NOT NULL,
    source ENUM('system','form','manual') NOT NULL DEFAULT 'system',
    tagged_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    FOREIGN KEY (customer_id) REFERENCES customer(id) ON DELETE CASCADE,
    FOREIGN KEY (tag_id) REFERENCES tag(id),
    UNIQUE KEY uk_customer_tag (customer_id, tag_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='客户标签关联表';

-- agent_alert：异常记录
-- 异常记录表
CREATE TABLE IF NOT EXISTS agent_alert (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    agent_userid VARCHAR(100) NULL COMMENT '员工ID（系统告警时为 NULL）',
    alert_type VARCHAR(50) NOT NULL COMMENT 'add_fail/transfer_fail/melt/empty_backup/wechat_unavailable/traffic_spike',  -- 异常类型枚举
    severity ENUM('low','medium','high') NOT NULL DEFAULT 'medium',
    detail JSON COMMENT '异常详情',
    auto_action ENUM('none','paused','removed','melted') DEFAULT 'none',
    status ENUM('open','resolved','auto_resolved') NOT NULL DEFAULT 'open',
    resolved_by VARCHAR(100) COMMENT '处理人',
    resolved_at DATETIME COMMENT '处理时间',
    last_seen_at DATETIME NULL COMMENT '最近一次命中时间',
    occurrence_count INT NOT NULL DEFAULT 1 COMMENT '累计命中次数',
    qr_code_id BIGINT COMMENT '关联活码',
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    INDEX idx_agent_status (agent_userid, status),
    INDEX idx_created (created_at),
    INDEX idx_type_status_key (alert_type, status, agent_userid, qr_code_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='异常记录表';

-- customer_transfer：继承记录
-- 继承记录表
CREATE TABLE IF NOT EXISTS customer_transfer (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    customer_id BIGINT NOT NULL COMMENT '客户ID',
    from_userid VARCHAR(100) NOT NULL COMMENT '转出（接待员）',
    to_userid VARCHAR(100) NOT NULL COMMENT '目标（服务老师）',
    qr_code_id BIGINT COMMENT '来源活码',
    transfer_time DATETIME COMMENT '发起时间',
    confirm_time DATETIME COMMENT '确认时间',
    status ENUM('pending_confirm','confirmed','rejected','timeout','api_failed','retry_limit') NOT NULL DEFAULT 'pending_confirm',  -- pending_confirm 待确认 / confirmed 已确认 / rejected 已拒绝 / timeout 超时 / api_failed 接口失败 / retry_limit 达重试上限
    retry_count INT NOT NULL DEFAULT 0 COMMENT 'API重试次数 (api_failed状态)',
    poll_count INT NOT NULL DEFAULT 0 COMMENT '轮询追踪次数 (pending_confirm状态)',
    next_retry_at DATETIME COMMENT '下次重试时间 (api_failed退避重试)',
    fail_reason VARCHAR(500) COMMENT '失败原因',
    form_filled_at_transfer BOOLEAN COMMENT '继承时是否已填写收集表单',
    note_sent BOOLEAN NOT NULL DEFAULT FALSE COMMENT '继承备注是否已写入',
    greeting_sent BOOLEAN NOT NULL DEFAULT FALSE COMMENT '交接欢迎语是否已发送',
    greeting_permanent_fail BOOLEAN NOT NULL DEFAULT FALSE COMMENT '欢迎语是否永久失败（区分真正成功和放弃重试）',
    greeting_type ENUM('filled','unfilled') COMMENT '已填写版/未填写版',
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    version INT NOT NULL DEFAULT 0 COMMENT '乐观锁版本号',
    FOREIGN KEY (customer_id) REFERENCES customer(id) ON DELETE CASCADE,
    INDEX idx_customer_transfer (customer_id),
    INDEX idx_status (status),
    INDEX idx_transfer_time (transfer_time)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='客户继承记录表';

-- customer_transfer 新增字段（V7 迁移：拆解 retryCount 语义 + 乐观锁）
-- 动态 SQL 检查 INFORMATION_SCHEMA 兼容旧版 MySQL（不支持 ADD COLUMN IF NOT EXISTS）
SET @stmt = (SELECT IF(
    (SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'customer_transfer' AND COLUMN_NAME = 'poll_count') = 0,
    'ALTER TABLE customer_transfer ADD COLUMN poll_count INT NOT NULL DEFAULT 0 COMMENT ''轮询追踪次数 (pending_confirm状态)'' AFTER retry_count',
    'SELECT 1'));
PREPARE stmt FROM @stmt; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @stmt = (SELECT IF(
    (SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'customer_transfer' AND COLUMN_NAME = 'version') = 0,
    'ALTER TABLE customer_transfer ADD COLUMN version INT NOT NULL DEFAULT 0 COMMENT ''乐观锁版本号'' AFTER updated_at',
    'SELECT 1'));
PREPARE stmt FROM @stmt; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 历史数据迁移：将现有 retry_count 值复制到 poll_count（仅影响 pending_confirm 行）
UPDATE customer_transfer SET poll_count = retry_count WHERE status = 'pending_confirm' AND poll_count = 0;

-- customer_transfer 新增字段（V15 迁移：api_failed 退避重试时间）
SET @stmt = (SELECT IF(
    (SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'customer_transfer' AND COLUMN_NAME = 'next_retry_at') = 0,
    'ALTER TABLE customer_transfer ADD COLUMN next_retry_at DATETIME COMMENT ''下次重试时间 (api_failed退避重试)'' AFTER poll_count',
    'SELECT 1'));
PREPARE stmt FROM @stmt; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- daily_report：日报表
-- 日报表
CREATE TABLE IF NOT EXISTS daily_report (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    date DATE NOT NULL UNIQUE COMMENT '统计日期',
    total_scan INT NOT NULL DEFAULT 0,
    total_add INT NOT NULL DEFAULT 0,
    total_add_fail INT NOT NULL DEFAULT 0,
    total_transfer INT NOT NULL DEFAULT 0,
    total_transfer_ok INT NOT NULL DEFAULT 0,
    total_rotate INT NOT NULL DEFAULT 0,
    total_alert INT NOT NULL DEFAULT 0,
    active_qr INT NOT NULL DEFAULT 0,
    full_qr INT NOT NULL DEFAULT 0,
    blocked_agent INT NOT NULL DEFAULT 0,
    melted_agent INT NOT NULL DEFAULT 0,
    detail_json JSON COMMENT '活码/员工明细快照',
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='日报表';

-- operation_log：操作日志
-- 操作日志表
CREATE TABLE IF NOT EXISTS operation_log (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    operator VARCHAR(100) COMMENT '操作人',
    action VARCHAR(100) NOT NULL COMMENT '操作类型',
    target_type VARCHAR(50) COMMENT '操作对象类型',
    target_id VARCHAR(100) COMMENT '操作对象ID',
    detail JSON COMMENT '操作详情',
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    INDEX idx_created (created_at),
    INDEX idx_target (target_type, target_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='操作日志表';

-- users：系统用户
-- 系统用户表，用于管理后台登录认证
CREATE TABLE IF NOT EXISTS users (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    username VARCHAR(50) NOT NULL UNIQUE COMMENT '登录用户名',
    password_hash VARCHAR(255) NOT NULL COMMENT 'BCrypt 密码哈希',
    display_name VARCHAR(100) NOT NULL COMMENT '显示名称',
    role ENUM('admin','operator') NOT NULL DEFAULT 'operator' COMMENT '角色: admin/operator',
    enabled TINYINT(1) NOT NULL DEFAULT 1 COMMENT '是否启用',
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    INDEX idx_username (username),
    INDEX idx_enabled (enabled)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='系统用户表';

-- ============================================
-- 新增表：下载中心
-- ============================================

-- qr_download_log：活码下载日志
CREATE TABLE IF NOT EXISTS qr_download_log (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    qr_code_id BIGINT NOT NULL COMMENT '活码ID',
    agent_userid VARCHAR(100) NOT NULL COMMENT '下载员工企微userid',
    downloaded_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '下载时间',
    ip_address VARCHAR(50) COMMENT '下载来源IP',
    CONSTRAINT fk_download_qrcode FOREIGN KEY (qr_code_id) REFERENCES qr_code(id),
    INDEX idx_log_qrcode (qr_code_id),
    INDEX idx_log_userid (agent_userid)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='活码下载日志';

-- district_manager：区县负责人配置
CREATE TABLE IF NOT EXISTS district_manager (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    region_city VARCHAR(50) NOT NULL COMMENT '城市',
    region_district VARCHAR(50) NOT NULL COMMENT '区/县',
    manager_userid VARCHAR(100) NOT NULL COMMENT '负责人企微userid',
    manager_name VARCHAR(100) NOT NULL COMMENT '负责人姓名',
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_district (region_city, region_district),
    INDEX idx_manager_city (region_city)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='区县负责人配置';

-- region_welcome_config：地区欢迎语与小程序卡配置
CREATE TABLE IF NOT EXISTS region_welcome_config (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    region_city VARCHAR(50) NOT NULL COMMENT '城市',
    region_district VARCHAR(50) NOT NULL COMMENT '区县',
    welcome_text VARCHAR(500) COMMENT '覆盖用欢迎语文案',
    mp_appid VARCHAR(64) COMMENT '小程序 appid',
    mp_page VARCHAR(512) COMMENT '小程序落地页',
    mp_title VARCHAR(64) COMMENT '小程序卡标题',
    mp_cover_url VARCHAR(512) COMMENT '封面访问地址',
    mp_cover_key VARCHAR(512) COMMENT '封面存储键',
    mp_pic_media_id VARCHAR(512) COMMENT '企微临时素材 media_id',
    mp_media_uploaded_at DATETIME COMMENT '素材上传时间',
    video_key VARCHAR(512) COMMENT '视频存储键',
    video_url VARCHAR(512) COMMENT '视频访问地址',
    video_media_id VARCHAR(512) COMMENT '企微临时素材 media_id（视频）',
    video_media_uploaded_at DATETIME COMMENT '视频素材上传时间',
    enabled BOOLEAN NOT NULL DEFAULT TRUE COMMENT '启用开关',
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    INDEX idx_rwc_city (region_city)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='地区欢迎语与小程序卡配置';

-- region_welcome_config_school：地区欢迎语配置 ↔ 学校关联（一条配置可挂多校；无行=区县通用）
CREATE TABLE IF NOT EXISTS region_welcome_config_school (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    config_id BIGINT NOT NULL COMMENT '所属地区欢迎语配置ID',
    school_id VARCHAR(64) NOT NULL COMMENT '学校ID（全局唯一）',
    school_name VARCHAR(128) NOT NULL COMMENT '学校名称（展示用）',
    UNIQUE KEY uk_rwcs_school (school_id),
    INDEX idx_rwcs_config (config_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='地区欢迎语配置↔学校关联';

-- qr_rotate_log：活码轮换/扩容日志
CREATE TABLE IF NOT EXISTS qr_rotate_log (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    qr_code_id BIGINT NOT NULL COMMENT '关联活码ID',
    from_userid VARCHAR(100) COMMENT '轮换前负责老师userid（新增场景为空）',
    to_userid VARCHAR(100) NULL COMMENT '轮换后/新分配老师userid（纯下码无接替为空）',
    reason VARCHAR(500) COMMENT '轮换原因说明',
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    INDEX idx_rotate_qrcode (qr_code_id),
    INDEX idx_rotate_to_userid (to_userid),
    CONSTRAINT fk_rotate_qrcode FOREIGN KEY (qr_code_id) REFERENCES qr_code(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='活码轮换日志';

-- ============================================
-- 新增表：学校自助查询
-- ============================================

-- 学校主数据表（学校活码自助查询）
CREATE TABLE IF NOT EXISTS school (
    id              BIGINT AUTO_INCREMENT PRIMARY KEY,
    school_id       VARCHAR(64)  NOT NULL UNIQUE COMMENT '学校唯一标识',
    school_name     VARCHAR(128) NOT NULL COMMENT '学校名称',
    region_city     VARCHAR(64)  NOT NULL COMMENT '市州',
    region_district VARCHAR(64)  NOT NULL COMMENT '县区',
    has_qrcode      TINYINT(1)   NOT NULL DEFAULT 0 COMMENT '是否已有活码（冗余字段）',
    deleted         TINYINT(1)   NOT NULL DEFAULT 0 COMMENT '软删除标记',
    created_at      DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at      DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    INDEX idx_school_city_district (region_city, region_district),
    INDEX idx_school_school_id (school_id),
    INDEX idx_school_deleted (deleted),
    INDEX idx_school_name (school_name)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='学校主数据表';

-- 系统配置表（全局联系人等键值配置）
CREATE TABLE IF NOT EXISTS system_config (
    config_key   VARCHAR(64) PRIMARY KEY COMMENT '配置键',
    config_name  VARCHAR(100) DEFAULT NULL COMMENT '配置项中文名（后台展示用）',
    config_value TEXT         COMMENT '配置值',
    updated_at   DATETIME     DEFAULT NULL COMMENT '更新时间'
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='系统配置表';

-- 系统配置表 新增 config_name 列（兼容存量数据库）
SET @stmt = (SELECT IF(
    (SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'system_config' AND COLUMN_NAME = 'config_name') = 0,
    'ALTER TABLE system_config ADD COLUMN config_name VARCHAR(100) DEFAULT NULL COMMENT ''配置项中文名（后台展示用）'' AFTER config_key',
    'SELECT 1'));
PREPARE stmt FROM @stmt; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 活码访问日志表（统一员工下载 + 学校自助查询审计）
CREATE TABLE IF NOT EXISTS qr_access_log (
    id              BIGINT AUTO_INCREMENT PRIMARY KEY,
    qr_code_id      BIGINT        COMMENT '活码ID（关联 qr_code.id）',
    action          ENUM('view','download') NOT NULL DEFAULT 'view' COMMENT '行为类型',
    channel         ENUM('employee','school') NOT NULL DEFAULT 'school' COMMENT '来源渠道',
    user_identity   VARCHAR(128)  COMMENT '身份标识（员工=企微userid，学校=IP摘要）',
    accessed_at     DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '操作时间',
    ip_address      VARCHAR(45)   COMMENT '客户端IP',
    user_agent      VARCHAR(512)  COMMENT '浏览器User-Agent',
    INDEX idx_qal_qr_code (qr_code_id),
    INDEX idx_qal_channel (channel),
    INDEX idx_qal_accessed (accessed_at),
    INDEX idx_qal_action (action)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='活码访问日志表';

-- district_manager 扩展：负责人活码
-- 使用动态 SQL 检查 INFORMATION_SCHEMA 兼容旧版 MySQL（<8.0.29 不支持 ADD COLUMN IF NOT EXISTS）
SET @stmt = (SELECT IF(
    (SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'district_manager' AND COLUMN_NAME = 'qr_config_id') = 0,
    'ALTER TABLE district_manager ADD COLUMN qr_config_id VARCHAR(64) DEFAULT NULL COMMENT ''企微联系我 config_id''',
    'SELECT 1'));
PREPARE stmt FROM @stmt; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @stmt = (SELECT IF(
    (SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'district_manager' AND COLUMN_NAME = 'qr_url') = 0,
    'ALTER TABLE district_manager ADD COLUMN qr_url VARCHAR(512) DEFAULT NULL COMMENT ''负责人活码图片URL''',
    'SELECT 1'));
PREPARE stmt FROM @stmt; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 初始全局联系人配置
INSERT IGNORE INTO system_config (config_key, config_name, config_value) VALUES
('global_contact_name',      '全局联系人名称',         '火马客服'),
('global_contact_qr_config_id', '全局联系人二维码配置ID', ''),
('global_contact_qr_url',    '全局联系人二维码URL',     '');

-- 从已有活码中提取学校数据，使用 school_id 避免重复
INSERT IGNORE INTO school (school_id, school_name, region_city, region_district, has_qrcode)
SELECT DISTINCT school_id, school_name, region_city, region_district, 1
FROM qr_code
WHERE school_id IS NOT NULL AND school_name IS NOT NULL
  AND region_city IS NOT NULL AND region_district IS NOT NULL;

-- ============================================
-- 性能索引（2026-06-20 风险修复）
-- 使用动态 SQL 兼容不支持 CREATE INDEX IF NOT EXISTS 的 MySQL 版本
-- ============================================

-- customer: data_needs_repair 列（DataFill 降级标记）
SET @stmt = (SELECT IF(
    (SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'customer' AND COLUMN_NAME = 'data_needs_repair') = 0,
    'ALTER TABLE customer ADD COLUMN data_needs_repair TINYINT(1) NOT NULL DEFAULT 0 COMMENT ''数据填充降级标记''',
    'SELECT 1'));
PREPARE stmt FROM @stmt; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 全局池: 按状态+优先级排序（替代 filesort）
SET @stmt = (SELECT IF(
    (SELECT COUNT(*) FROM INFORMATION_SCHEMA.STATISTICS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'global_agent_pool' AND INDEX_NAME = 'idx_pool_status_sort') = 0,
    'CREATE INDEX idx_pool_status_sort ON global_agent_pool (status, sort_order)',
    'SELECT 1'));
PREPARE stmt FROM @stmt; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- qr_agent: 按活码+优先级排序
SET @stmt = (SELECT IF(
    (SELECT COUNT(*) FROM INFORMATION_SCHEMA.STATISTICS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'qr_agent' AND INDEX_NAME = 'idx_qr_agent_sort') = 0,
    'CREATE INDEX idx_qr_agent_sort ON qr_agent (qr_code_id, sort_order)',
    'SELECT 1'));
PREPARE stmt FROM @stmt; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- qr_agent: 按活码+状态筛选
SET @stmt = (SELECT IF(
    (SELECT COUNT(*) FROM INFORMATION_SCHEMA.STATISTICS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'qr_agent' AND INDEX_NAME = 'idx_qr_agent_status') = 0,
    'CREATE INDEX idx_qr_agent_status ON qr_agent (qr_code_id, status)',
    'SELECT 1'));
PREPARE stmt FROM @stmt; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- qr_agent: 按员工+状态筛选（员工管理页）
SET @stmt = (SELECT IF(
    (SELECT COUNT(*) FROM INFORMATION_SCHEMA.STATISTICS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'qr_agent' AND INDEX_NAME = 'idx_agent_qr_status') = 0,
    'CREATE INDEX idx_agent_qr_status ON qr_agent (agent_userid, status)',
    'SELECT 1'));
PREPARE stmt FROM @stmt; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- agent_alert: 按状态+创建时间（告警列表页）
SET @stmt = (SELECT IF(
    (SELECT COUNT(*) FROM INFORMATION_SCHEMA.STATISTICS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'agent_alert' AND INDEX_NAME = 'idx_alert_status_created') = 0,
    'CREATE INDEX idx_alert_status_created ON agent_alert (status, created_at)',
    'SELECT 1'));
PREPARE stmt FROM @stmt; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- agent_alert: 复合索引（员工+类型+状态+时间，高频查询）
SET @stmt = (SELECT IF(
    (SELECT COUNT(*) FROM INFORMATION_SCHEMA.STATISTICS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'agent_alert' AND INDEX_NAME = 'idx_alert_agent_type_status_created') = 0,
    'CREATE INDEX idx_alert_agent_type_status_created ON agent_alert (agent_userid, alert_type, status, created_at)',
    'SELECT 1'));
PREPARE stmt FROM @stmt; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- agent_alert: 按严重级别+时间（巡检用）
SET @stmt = (SELECT IF(
    (SELECT COUNT(*) FROM INFORMATION_SCHEMA.STATISTICS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'agent_alert' AND INDEX_NAME = 'idx_alert_severity_created') = 0,
    'CREATE INDEX idx_alert_severity_created ON agent_alert (severity, created_at)',
    'SELECT 1'));
PREPARE stmt FROM @stmt; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- agent_alert: 按活码ID（活码详情页告警列表）
SET @stmt = (SELECT IF(
    (SELECT COUNT(*) FROM INFORMATION_SCHEMA.STATISTICS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'agent_alert' AND INDEX_NAME = 'idx_alert_qr_code') = 0,
    'CREATE INDEX idx_alert_qr_code ON agent_alert (qr_code_id)',
    'SELECT 1'));
PREPARE stmt FROM @stmt; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- agent_alert: 允许系统告警不关联具体员工（agent_userid 改为 NULL）
SET @stmt = (SELECT IF(
    (SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'agent_alert' AND COLUMN_NAME = 'agent_userid' AND IS_NULLABLE = 'NO') > 0,
    'ALTER TABLE agent_alert MODIFY COLUMN agent_userid VARCHAR(100) NULL COMMENT ''员工ID（系统告警时为 NULL）''',
    'SELECT 1'));
PREPARE stmt FROM @stmt; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- agent_alert: 移除 agent_userid 外键（告警为弱关联，允许任意 userid；且避免插入告警时对父行加共享锁、与 FOR UPDATE 悲观锁死锁）
SET @stmt = (SELECT IF(
    (SELECT COUNT(*) FROM INFORMATION_SCHEMA.REFERENTIAL_CONSTRAINTS
     WHERE CONSTRAINT_SCHEMA = DATABASE() AND TABLE_NAME = 'agent_alert' AND REFERENCED_TABLE_NAME = 'agent') > 0,
    CONCAT('ALTER TABLE agent_alert DROP FOREIGN KEY `',
           (SELECT CONSTRAINT_NAME FROM INFORMATION_SCHEMA.REFERENTIAL_CONSTRAINTS
            WHERE CONSTRAINT_SCHEMA = DATABASE() AND TABLE_NAME = 'agent_alert' AND REFERENCED_TABLE_NAME = 'agent' LIMIT 1), '`'),
    'SELECT 1'));
PREPARE stmt FROM @stmt; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- qr_rotate_log: 按活码+时间（轮换记录查询）
SET @stmt = (SELECT IF(
    (SELECT COUNT(*) FROM INFORMATION_SCHEMA.STATISTICS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'qr_rotate_log' AND INDEX_NAME = 'idx_rotate_qrcode_created') = 0,
    'CREATE INDEX idx_rotate_qrcode_created ON qr_rotate_log (qr_code_id, created_at)',
    'SELECT 1'));
PREPARE stmt FROM @stmt; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- qr_download_log: 按员工+下载时间（下载历史查询）
SET @stmt = (SELECT IF(
    (SELECT COUNT(*) FROM INFORMATION_SCHEMA.STATISTICS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'qr_download_log' AND INDEX_NAME = 'idx_log_userid_downloaded') = 0,
    'CREATE INDEX idx_log_userid_downloaded ON qr_download_log (agent_userid, downloaded_at)',
    'SELECT 1'));
PREPARE stmt FROM @stmt; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- employee: 在职员工按姓名排序（员工选择器）
SET @stmt = (SELECT IF(
    (SELECT COUNT(*) FROM INFORMATION_SCHEMA.STATISTICS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'employee' AND INDEX_NAME = 'idx_employee_active_name') = 0,
    'CREATE INDEX idx_employee_active_name ON employee (active, name)',
    'SELECT 1'));
PREPARE stmt FROM @stmt; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- customer: 排行榜（按员工+添加时间）
SET @stmt = (SELECT IF(
    (SELECT COUNT(*) FROM INFORMATION_SCHEMA.STATISTICS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'customer' AND INDEX_NAME = 'idx_customer_add_time_agent') = 0,
    'CREATE INDEX idx_customer_add_time_agent ON customer (add_time, added_agent)',
    'SELECT 1'));
PREPARE stmt FROM @stmt; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- customer: 排行榜（按活码+添加时间）
SET @stmt = (SELECT IF(
    (SELECT COUNT(*) FROM INFORMATION_SCHEMA.STATISTICS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'customer' AND INDEX_NAME = 'idx_customer_add_time_qr') = 0,
    'CREATE INDEX idx_customer_add_time_qr ON customer (add_time, source_qr_id)',
    'SELECT 1'));
PREPARE stmt FROM @stmt; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- customer: 按添加时间+状态（日报统计）
SET @stmt = (SELECT IF(
    (SELECT COUNT(*) FROM INFORMATION_SCHEMA.STATISTICS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'customer' AND INDEX_NAME = 'idx_customer_add_time_status') = 0,
    'CREATE INDEX idx_customer_add_time_status ON customer (add_time, status)',
    'SELECT 1'));
PREPARE stmt FROM @stmt; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- customer_tag: 按标签ID查询关联客户
SET @stmt = (SELECT IF(
    (SELECT COUNT(*) FROM INFORMATION_SCHEMA.STATISTICS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'customer_tag' AND INDEX_NAME = 'idx_customer_tag_tag_id') = 0,
    'CREATE INDEX idx_customer_tag_tag_id ON customer_tag (tag_id)',
    'SELECT 1'));
PREPARE stmt FROM @stmt; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- operation_log: 按操作类型+时间（审计查询）
SET @stmt = (SELECT IF(
    (SELECT COUNT(*) FROM INFORMATION_SCHEMA.STATISTICS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'operation_log' AND INDEX_NAME = 'idx_operation_log_action_created') = 0,
    'CREATE INDEX idx_operation_log_action_created ON operation_log (action, created_at)',
    'SELECT 1'));
PREPARE stmt FROM @stmt; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- operation_log: 按操作人+时间（审计追溯"谁做的"）
SET @stmt = (SELECT IF(
    (SELECT COUNT(*) FROM INFORMATION_SCHEMA.STATISTICS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'operation_log' AND INDEX_NAME = 'idx_operation_log_operator_created') = 0,
    'CREATE INDEX idx_operation_log_operator_created ON operation_log (operator, created_at)',
    'SELECT 1'));
PREPARE stmt FROM @stmt; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- customer_transfer: 按状态+重试次数（继承监控）
SET @stmt = (SELECT IF(
    (SELECT COUNT(*) FROM INFORMATION_SCHEMA.STATISTICS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'customer_transfer' AND INDEX_NAME = 'idx_transfer_status_retry') = 0,
    'CREATE INDEX idx_transfer_status_retry ON customer_transfer (status, retry_count)',
    'SELECT 1'));
PREPARE stmt FROM @stmt; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- customer_transfer: 按状态+轮询次数（trackResults 追踪）
SET @stmt = (SELECT IF(
    (SELECT COUNT(*) FROM INFORMATION_SCHEMA.STATISTICS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'customer_transfer' AND INDEX_NAME = 'idx_transfer_status_poll') = 0,
    'CREATE INDEX idx_transfer_status_poll ON customer_transfer (status, poll_count)',
    'SELECT 1'));
PREPARE stmt FROM @stmt; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- qr_code: 按学校名称搜索（管理后台搜索）
SET @stmt = (SELECT IF(
    (SELECT COUNT(*) FROM INFORMATION_SCHEMA.STATISTICS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'qr_code' AND INDEX_NAME = 'idx_qr_code_school_name') = 0,
    'CREATE INDEX idx_qr_code_school_name ON qr_code (school_name)',
    'SELECT 1'));
PREPARE stmt FROM @stmt; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- ============================================
-- 新增功能：欢迎语·收集表单·在职继承
-- ============================================

-- form_template：表单模板
CREATE TABLE IF NOT EXISTS form_template (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    name VARCHAR(100) NOT NULL COMMENT '模板名称',
    description VARCHAR(500) COMMENT '备注',
    subtitle VARCHAR(200) COMMENT '表单页副标题，为空使用系统默认',
    card_title VARCHAR(100) COMMENT '卡片标题，为空使用默认',
    card_desc VARCHAR(500) COMMENT '卡片描述，为空使用默认',
    card_pic_url VARCHAR(500) COMMENT '卡片图片链接，为空不传',
    fields JSON NOT NULL COMMENT '字段定义',
    tag_mapping JSON NOT NULL COMMENT '字段→打标/备注映射规则',
    remark_template VARCHAR(500) COMMENT '备注模板, 如 {{child_name}}-{{grade}}{{class}}',
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='表单模板';

-- form_template 新增字段（兼容旧表）
SET @stmt = (SELECT IF(
    (SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'form_template' AND COLUMN_NAME = 'subtitle') = 0,
    'ALTER TABLE form_template ADD COLUMN subtitle VARCHAR(200) COMMENT ''表单页副标题，为空使用系统默认''',
    'SELECT 1'));
PREPARE stmt FROM @stmt; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- form_template 新增卡片字段（兼容旧表）
SET @stmt = (SELECT IF(
    (SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'form_template' AND COLUMN_NAME = 'card_title') = 0,
    'ALTER TABLE form_template ADD COLUMN card_title VARCHAR(100) COMMENT ''卡片标题，为空使用默认''',
    'SELECT 1'));
PREPARE stmt FROM @stmt; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @stmt = (SELECT IF(
    (SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'form_template' AND COLUMN_NAME = 'card_desc') = 0,
    'ALTER TABLE form_template ADD COLUMN card_desc VARCHAR(500) COMMENT ''卡片描述，为空使用默认''',
    'SELECT 1'));
PREPARE stmt FROM @stmt; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @stmt = (SELECT IF(
    (SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'form_template' AND COLUMN_NAME = 'card_pic_url') = 0,
    'ALTER TABLE form_template ADD COLUMN card_pic_url VARCHAR(500) COMMENT ''卡片图片链接，为空不传''',
    'SELECT 1'));
PREPARE stmt FROM @stmt; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- form_submission：表单提交记录
CREATE TABLE IF NOT EXISTS form_submission (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    form_template_id BIGINT NOT NULL COMMENT 'FK→form_template.id',
    customer_id BIGINT NOT NULL COMMENT 'FK→customer.id',
    qr_code_id BIGINT COMMENT '来源活码',
    field_data JSON NOT NULL COMMENT '提交数据',
    school_name VARCHAR(100) COMMENT '客户填写的学校名称（区域联盟场景）',
    tags_applied VARCHAR(500) COMMENT '已打标签,逗号分隔',
    remark_updated VARCHAR(500) COMMENT '已设备注',
    submitted_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    INDEX idx_fs_customer (customer_id),
    INDEX idx_fs_template (form_template_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='表单提交记录';

-- form_submission 新增字段（兼容旧表）
SET @stmt = (SELECT IF(
    (SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'form_submission' AND COLUMN_NAME = 'school_name') = 0,
    'ALTER TABLE form_submission ADD COLUMN school_name VARCHAR(100) COMMENT ''客户填写的学校名称（区域联盟场景）''',
    'SELECT 1'));
PREPARE stmt FROM @stmt; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- qr_code_group：活码分组（教育联盟）
CREATE TABLE IF NOT EXISTS qr_code_group (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    name VARCHAR(100) NOT NULL COMMENT '分组名称',
    region_city VARCHAR(50) COMMENT '市州',
    region_district VARCHAR(50) NOT NULL COMMENT '县区',
    group_type VARCHAR(20) NOT NULL DEFAULT 'alliance' COMMENT 'alliance=教育联盟',
    default_welcome_text VARCHAR(500) COMMENT '分组默认欢迎语',
    default_form_template_id BIGINT COMMENT 'FK→form_template.id',
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='活码分组（教育联盟）';

-- qr_code_group 新增字段（联盟活码 + 学校列表）
SET @stmt = (SELECT IF(
    (SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'qr_code_group' AND COLUMN_NAME = 'qr_code_id') = 0,
    'ALTER TABLE qr_code_group ADD COLUMN qr_code_id BIGINT COMMENT ''联盟关联的单一活码ID''',
    'SELECT 1'));
PREPARE stmt FROM @stmt; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @stmt = (SELECT IF(
    (SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'qr_code_group' AND COLUMN_NAME = 'school_list') = 0,
    'ALTER TABLE qr_code_group ADD COLUMN school_list TEXT COMMENT ''联盟包含的学校列表，一行一个''',
    'SELECT 1'));
PREPARE stmt FROM @stmt; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- qr_code_group.qr_code_id 唯一约束（一个活码只能属于一个联盟，MySQL UNIQUE 允许多个 NULL）
SET @stmt = (SELECT IF(
    (SELECT COUNT(*) FROM INFORMATION_SCHEMA.STATISTICS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'qr_code_group' AND INDEX_NAME = 'uk_qr_code_id') = 0,
    'CREATE UNIQUE INDEX uk_qr_code_id ON qr_code_group (qr_code_id)',
    'SELECT 1'));
PREPARE stmt FROM @stmt; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- qr_code 新增字段（欢迎语+表单+分组）
SET @stmt = (SELECT IF(
    (SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'qr_code' AND COLUMN_NAME = 'form_template_id') = 0,
    'ALTER TABLE qr_code ADD COLUMN form_template_id BIGINT COMMENT ''FK→form_template, null=无表单''',
    'SELECT 1'));
PREPARE stmt FROM @stmt; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @stmt = (SELECT IF(
    (SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'qr_code' AND COLUMN_NAME = 'welcome_text') = 0,
    'ALTER TABLE qr_code ADD COLUMN welcome_text VARCHAR(500) COMMENT ''欢迎语, null=继承分组/系统默认''',
    'SELECT 1'));
PREPARE stmt FROM @stmt; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @stmt = (SELECT IF(
    (SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'qr_code' AND COLUMN_NAME = 'group_id') = 0,
    'ALTER TABLE qr_code ADD COLUMN group_id BIGINT COMMENT ''FK→qr_code_group, null=未分组''',
    'SELECT 1'));
PREPARE stmt FROM @stmt; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 系统配置：默认欢迎语
INSERT IGNORE INTO system_config (config_key, config_name, config_value) VALUES
('default_welcome_text', '默认欢迎语', '{{school_name}}家长您好～欢迎加入XX书店家校服务！');

-- ============================================
-- 在职继承问候语可配置化：qr_code 新增 4 列 + system_config 全局默认值
-- ============================================

-- qr_code: transfer_greeting_enabled（NULL=使用系统默认）
SET @stmt = (SELECT IF(
    (SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'qr_code' AND COLUMN_NAME = 'transfer_greeting_enabled') = 0,
    'ALTER TABLE qr_code ADD COLUMN transfer_greeting_enabled TINYINT(1) DEFAULT NULL COMMENT ''NULL=使用系统默认''',
    'SELECT 1'));
PREPARE stmt FROM @stmt; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- qr_code: transfer_filled_note（NULL=使用系统默认）
SET @stmt = (SELECT IF(
    (SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'qr_code' AND COLUMN_NAME = 'transfer_filled_note') = 0,
    'ALTER TABLE qr_code ADD COLUMN transfer_filled_note VARCHAR(500) DEFAULT NULL COMMENT ''已填写备注模板, NULL=使用系统默认''',
    'SELECT 1'));
PREPARE stmt FROM @stmt; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- qr_code: transfer_filled_greeting（NULL=使用系统默认）
SET @stmt = (SELECT IF(
    (SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'qr_code' AND COLUMN_NAME = 'transfer_filled_greeting') = 0,
    'ALTER TABLE qr_code ADD COLUMN transfer_filled_greeting VARCHAR(500) DEFAULT NULL COMMENT ''已填写问候语模板, NULL=使用系统默认''',
    'SELECT 1'));
PREPARE stmt FROM @stmt; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- qr_code: transfer_unfilled_greeting（NULL=使用系统默认）
SET @stmt = (SELECT IF(
    (SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'qr_code' AND COLUMN_NAME = 'transfer_unfilled_greeting') = 0,
    'ALTER TABLE qr_code ADD COLUMN transfer_unfilled_greeting VARCHAR(500) DEFAULT NULL COMMENT ''未填写问候语模板, NULL=使用系统默认''',
    'SELECT 1'));
PREPARE stmt FROM @stmt; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- qr_code: transfer_success_msg（NULL=使用系统默认，空字符串=不发送通知）
SET @stmt = (SELECT IF(
    (SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'qr_code' AND COLUMN_NAME = 'transfer_success_msg') = 0,
    'ALTER TABLE qr_code ADD COLUMN transfer_success_msg VARCHAR(200) DEFAULT NULL COMMENT ''转接成功通知, NULL=使用系统默认, 空字符串=不发送''',
    'SELECT 1'));
PREPARE stmt FROM @stmt; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 系统配置：在职继承问候语全局默认值
INSERT IGNORE INTO system_config (config_key, config_name, config_value) VALUES
('transfer_greeting_enabled_default', '默认启用交接欢迎语', 'true'),
('transfer_filled_note_default', '默认已填写客户备注', '{{grade}}{{class}} | 孩子：{{child_name}} | 来源：{{school_name}}'),
('transfer_filled_greeting_default', '默认已填写客户欢迎语', '{{parent_name}}您好～我是{{school_name}}的专属服务老师{{teacher_name}}，以后孩子的学习资料和购书优惠都由我为您服务 📚'),
('transfer_unfilled_greeting_default', '默认未填写客户欢迎语', '{{parent_name}}您好～我是{{school_name}}的{{teacher_name}}！为了给您精准推荐适合孩子的学习资料和优惠，请先花30秒填写一下孩子信息哦👇 📚 {{form_link}}'),
('transfer_success_msg_default', '默认转接成功通知', '家长您好，已为您精准匹配到对应的服务专员，后续我的同事{{teacher_name}}将接替我的工作，继续为您服务。');

-- ============================================
-- 场景分配优化：scene + department_id 字段
-- ============================================

-- qr_code: scene 列（场景枚举）
SET @stmt = (SELECT IF(
    (SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'qr_code' AND COLUMN_NAME = 'scene') = 0,
    'ALTER TABLE qr_code ADD COLUMN scene ENUM(''daily_push'',''parent_meeting'')
        NOT NULL DEFAULT ''daily_push'' COMMENT ''场景：日常推送/家长会''',
    'SELECT 1'));
PREPARE stmt FROM @stmt; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- qr_code: department_id 列（所属企微部门）
SET @stmt = (SELECT IF(
    (SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'qr_code' AND COLUMN_NAME = 'department_id') = 0,
    'ALTER TABLE qr_code ADD COLUMN department_id BIGINT
        COMMENT ''所属企微部门ID（扩容时同部门优先取人）''',
    'SELECT 1'));
PREPARE stmt FROM @stmt; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- global_agent_pool: department_id 列（员工所属部门）
SET @stmt = (SELECT IF(
    (SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'global_agent_pool' AND COLUMN_NAME = 'department_id') = 0,
    'ALTER TABLE global_agent_pool ADD COLUMN department_id BIGINT
        COMMENT ''员工所属企微部门ID（从Employee同步，取主部门）''',
    'SELECT 1'));
PREPARE stmt FROM @stmt; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 部门索引（加速同部门 standby 查询）
SET @stmt = (SELECT IF(
    (SELECT COUNT(*) FROM INFORMATION_SCHEMA.STATISTICS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'global_agent_pool' AND INDEX_NAME = 'idx_pool_dept') = 0,
    'CREATE INDEX idx_pool_dept ON global_agent_pool(department_id, status, sort_order)',
    'SELECT 1'));
PREPARE stmt FROM @stmt; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- ============================================
-- 学校分类：类别层级的默认欢迎语与表单继承
-- ============================================

-- school_category：学校分类表
CREATE TABLE IF NOT EXISTS school_category (
    id                        BIGINT AUTO_INCREMENT PRIMARY KEY,
    name                      VARCHAR(100) NOT NULL COMMENT '分类名称',
    sort_order                INT NOT NULL DEFAULT 0 COMMENT '排序（越小越靠前）',
    default_welcome_text      VARCHAR(500) COMMENT '分类默认欢迎语，null=继承系统默认',
    default_form_template_id  BIGINT COMMENT 'FK→form_template.id，分类默认表单模板',
    created_at                DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at                DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_category_name (name)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='学校分类表';

-- 默认分类（向后兼容：已存在的学校 category_id=NULL 不受影响）
INSERT IGNORE INTO school_category (name) VALUES ('未分类');

-- school: category_id 列
SET @stmt = (SELECT IF(
    (SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'school' AND COLUMN_NAME = 'category_id') = 0,
    'ALTER TABLE school ADD COLUMN category_id BIGINT COMMENT ''FK→school_category.id，null=未分类''',
    'SELECT 1'));
PREPARE stmt FROM @stmt; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- school_category: grade_stages 列（学段列表，逗号分隔，空/NULL=图片版兜底全部年级）
SET @stmt = (SELECT IF(
    (SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'school_category' AND COLUMN_NAME = 'grade_stages') = 0,
    'ALTER TABLE school_category ADD COLUMN grade_stages VARCHAR(100) COMMENT ''学段列表（逗号分隔，如 小学,初中），空=兜底全部年级''',
    'SELECT 1'));
PREPARE stmt FROM @stmt; EXECUTE stmt; DEALLOCATE PREPARE stmt;

-- 回填现有分类的学段（幂等：仅当 grade_stages 为空时回填，不覆盖运营后续修改）
UPDATE school_category SET grade_stages='小学'       WHERE name='小学'       AND (grade_stages IS NULL OR grade_stages='');
UPDATE school_category SET grade_stages='初中'       WHERE name='初中'       AND (grade_stages IS NULL OR grade_stages='');
UPDATE school_category SET grade_stages='高中'       WHERE name='高中'       AND (grade_stages IS NULL OR grade_stages='');
UPDATE school_category SET grade_stages='幼儿园'     WHERE name='幼儿园'     AND (grade_stages IS NULL OR grade_stages='');
UPDATE school_category SET grade_stages='小学,初中'     WHERE name='九年一贯制'   AND (grade_stages IS NULL OR grade_stages='');
UPDATE school_category SET grade_stages='初中,高中'     WHERE name='完全中学'    AND (grade_stages IS NULL OR grade_stages='');
UPDATE school_category SET grade_stages='小学,初中,高中' WHERE name='十二年制'    AND (grade_stages IS NULL OR grade_stages='');
UPDATE school_category SET grade_stages='幼儿园,小学'   WHERE name='幼小'       AND (grade_stages IS NULL OR grade_stages='');
UPDATE school_category SET grade_stages='幼儿园,小学,初中' WHERE name='幼小初'  AND (grade_stages IS NULL OR grade_stages='');
UPDATE school_category SET grade_stages='高中'       WHERE name='中等专业学校' AND (grade_stages IS NULL OR grade_stages='');

-- 统一年级命名：初一/初二/初三 → 七年级/八年级/九年级（与图片版/县区码一致，避免标签分裂）
UPDATE form_template
SET fields = REPLACE(REPLACE(REPLACE(fields, '初一', '七年级'), '初二', '八年级'), '初三', '九年级')
WHERE fields LIKE '%初一%' OR fields LIKE '%初二%' OR fields LIKE '%初三%';

-- ============================================
-- 数据修复（幂等 — 每次启动执行，填补 V4/V6 未被 Flyway 覆盖的缺口）
-- ============================================

-- V4: 修复空字符串欢迎语阻断继承 — 将所有层级的空白欢迎语置 NULL
UPDATE school_category SET default_welcome_text = NULL WHERE default_welcome_text = '';
UPDATE qr_code_group   SET default_welcome_text = NULL WHERE default_welcome_text = '';
UPDATE qr_code         SET welcome_text          = NULL WHERE welcome_text = '';

-- V6: V4 遗漏 — system_config 表的空白欢迎语也需置 NULL
UPDATE system_config   SET config_value = NULL WHERE config_key = 'default_welcome_text' AND config_value = '';

-- ============================================
-- 补发表单·送试题（未打标签家长再触达 + 静默打标）
-- ============================================

-- paper_link：试题内容链接（年级 × 科目）
CREATE TABLE IF NOT EXISTS paper_link (
    id         BIGINT AUTO_INCREMENT PRIMARY KEY,
    grade      VARCHAR(50)  NOT NULL COMMENT '年级',
    subject    VARCHAR(50)  NOT NULL COMMENT '科目',
    title      VARCHAR(200) COMMENT '试题标题',
    paper_url  VARCHAR(500) NOT NULL COMMENT '试题图文永久链接',
    created_at DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_grade_subject (grade, subject)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='试题内容链接（年级×科目）';

-- form_resend_task：补发表单群发任务
CREATE TABLE IF NOT EXISTS form_resend_task (
    id               BIGINT AUTO_INCREMENT PRIMARY KEY,
    sender           VARCHAR(100) NOT NULL COMMENT '发送员工 userid（群发 sender）',
    external_userids JSON         NOT NULL COMMENT '该批客户 external_userid 列表（单批≤1万）',
    msgid            VARCHAR(100) COMMENT '企微群发返回的 msgid',
    fail_list        JSON         COMMENT '企微返回 fail_list（不可触达客户）',
    covered_count    INT          NOT NULL DEFAULT 0 COMMENT '覆盖人数',
    status           VARCHAR(20)  NOT NULL DEFAULT 'created' COMMENT 'created=待员工确认 / failed=调用失败',
    created_at       DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at       DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    INDEX idx_resend_sender (sender),
    INDEX idx_resend_status (status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='补发表单群发任务';

-- customer_openid_map：external_userid ↔ 公众号 openid 映射
CREATE TABLE IF NOT EXISTS customer_openid_map (
    id              BIGINT AUTO_INCREMENT PRIMARY KEY,
    external_userid VARCHAR(100) NOT NULL UNIQUE COMMENT '企微外部联系人ID',
    openid          VARCHAR(100) COMMENT '公众号 openid',
    appid           VARCHAR(100) COMMENT '公众号 appid',
    created_at      DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at      DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    INDEX idx_openid (openid)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='external_userid↔openid映射表';

-- 补发表单默认模板锚点：年级（单选）+ 科目（多选）
INSERT IGNORE INTO system_config (config_key, config_name, config_value) VALUES
('resend_form_template_id', '补发表单模板ID', '');

-- 收集表单全局版本（text=原解析链 / image=全站覆盖图片版）
INSERT IGNORE INTO system_config (config_key, config_name, config_value) VALUES
('collection_form_version', '收集表单全局版本', 'text');

-- 各年级语文课本封面图（图片版收集表单联动展示，年级名为主键）
CREATE TABLE IF NOT EXISTS grade_textbook_cover (
    grade_name VARCHAR(50)  NOT NULL COMMENT '年级名（如 一年级/高一）',
    image_url  VARCHAR(500) NOT NULL COMMENT '封面图访问路径',
    updated_at DATETIME     DEFAULT NULL COMMENT '更新时间',
    PRIMARY KEY (grade_name)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='各年级语文课本封面图';

-- ============================================
-- 客户删除关系事件（删除关系日报）
-- ============================================

-- customer_deletion_event：客户删除关系事件表
CREATE TABLE IF NOT EXISTS customer_deletion_event (
    id              BIGINT AUTO_INCREMENT PRIMARY KEY,
    external_userid VARCHAR(100) NOT NULL COMMENT '被删关系的客户 external_userid',
    userid          VARCHAR(100) NOT NULL COMMENT '被删关系的员工 userid',
    direction       VARCHAR(30)  NOT NULL COMMENT '删除方向: CUSTOMER_DELETED_AGENT / AGENT_DELETED_CUSTOMER',
    source          VARCHAR(50)  COMMENT '删除来源（仅员工删客户事件携带，如 DELETE_BY_TRANSFER），可为 null',
    deleted_at      DATETIME     NOT NULL COMMENT '删除发生时间',
    created_at      DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '记录创建时间',
    INDEX idx_deletion_direction_time (direction, deleted_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='客户删除关系事件表';

-- ============================================
-- customer_relation：客户-员工关系表（镜像企微 follow_user）
-- ============================================
CREATE TABLE IF NOT EXISTS customer_relation (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    customer_id BIGINT NOT NULL COMMENT '客户ID（customer.id）',
    employee_userid VARCHAR(100) NOT NULL COMMENT '添加该客户的员工userid（= follow_user 元素）',
    qr_code_id BIGINT COMMENT '来源活码ID（增量回调精确；全量同步从 customer 近似）',
    school_id VARCHAR(50) COMMENT '来源学校ID（增量回调精确；全量同步从 customer 近似）',
    add_time DATETIME COMMENT '该员工添加该客户的时间',
    status ENUM('active','removed') NOT NULL DEFAULT 'active',
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_customer_employee (customer_id, employee_userid),
    INDEX idx_employee (employee_userid),
    INDEX idx_qr (qr_code_id),
    INDEX idx_school (school_id),
    INDEX idx_status (status),
    FOREIGN KEY (customer_id) REFERENCES customer(id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='客户-员工关系表（镜像企微follow_user）';

-- ============================================
-- customer_transfer：复合索引 (customer_id, qr_code_id)
-- 服务去重维度切换（Task 6）后按 (customer_id, qr_code_id) 定位转移记录，
-- 动态 SQL 实现幂等创建（MySQL 8.0 不支持 CREATE INDEX IF NOT EXISTS）。
-- ============================================
SET @stmt = (SELECT IF(
    (SELECT COUNT(*) FROM INFORMATION_SCHEMA.STATISTICS
     WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'customer_transfer' AND INDEX_NAME = 'idx_transfer_customer_qr') = 0,
    'CREATE INDEX idx_transfer_customer_qr ON customer_transfer (customer_id, qr_code_id)',
    'SELECT 1'));
PREPARE stmt FROM @stmt; EXECUTE stmt; DEALLOCATE PREPARE stmt;
