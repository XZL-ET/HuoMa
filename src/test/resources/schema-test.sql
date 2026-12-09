-- ============================================
-- H2 测试数据库建表脚本
-- 与生产 MySQL schema.sql 表结构一致，语法适配 H2
-- ============================================

-- qr_code：活码
CREATE TABLE IF NOT EXISTS qr_code (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    school_name VARCHAR(100) NOT NULL,
    school_id VARCHAR(50) NOT NULL UNIQUE,
    region_city VARCHAR(50) NOT NULL,
    region_district VARCHAR(50) NOT NULL,
    qr_config_id VARCHAR(100),
    qr_url VARCHAR(500),
    qr_image_path VARCHAR(500),
    form_template_id BIGINT,
    welcome_text VARCHAR(500),
    group_id BIGINT,
    style_config JSON,
    welcome_config JSON,
    status VARCHAR(20) NOT NULL DEFAULT 'active'
        CHECK (status IN ('active','paused','full','no_agent')),
    rotate_mode VARCHAR(10) NOT NULL DEFAULT 'auto'
        CHECK (rotate_mode IN ('auto','manual')),
    warn_ratio INT DEFAULT 80,
    urgent_ratio INT DEFAULT 95,
    create_mode VARCHAR(20) NOT NULL DEFAULT 'manual'
        CHECK (create_mode IN ('manual','batch_import')),
    remark VARCHAR(500),
    transfer_target_userid VARCHAR(100),
    initial_agent_count INT DEFAULT 1,
    custom_tags VARCHAR(500),
    student_count INT,
    scene ENUM('daily_push','parent_meeting') NOT NULL DEFAULT 'daily_push',
    department_id BIGINT,
    transfer_greeting_enabled BOOLEAN,
    transfer_filled_note VARCHAR(500),
    transfer_filled_greeting VARCHAR(500),
    transfer_unfilled_greeting VARCHAR(500),
    transfer_success_msg VARCHAR(200),
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX IF NOT EXISTS idx_qr_school_id ON qr_code (school_id);
CREATE INDEX IF NOT EXISTS idx_qr_region ON qr_code (region_city, region_district);
CREATE INDEX IF NOT EXISTS idx_qr_status ON qr_code (status);
CREATE INDEX IF NOT EXISTS idx_qr_code_school_name ON qr_code (school_name);

-- agent：员工
CREATE TABLE IF NOT EXISTS agent (
    userid VARCHAR(100) PRIMARY KEY,
    name VARCHAR(100) NOT NULL,
    mobile VARCHAR(20),
    department VARCHAR(200),
    role VARCHAR(20) NOT NULL DEFAULT 'receptionist'
        CHECK (role IN ('receptionist','service','dual')),
    daily_total_cap INT NOT NULL DEFAULT 500,
    daily_total_used INT NOT NULL DEFAULT 0,
    overall_status VARCHAR(20) NOT NULL DEFAULT 'normal'
        CHECK (overall_status IN ('normal','warning','blocked','melted')),
    status_reason JSON,
    total_added INT NOT NULL DEFAULT 0,
    total_deleted INT NOT NULL DEFAULT 0,
    melted_count_24h INT NOT NULL DEFAULT 0,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX IF NOT EXISTS idx_agent_status ON agent (overall_status);
CREATE INDEX IF NOT EXISTS idx_agent_role ON agent (role);

-- employee：企微员工通讯录
CREATE TABLE IF NOT EXISTS employee (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    userid VARCHAR(100) NOT NULL UNIQUE,
    name VARCHAR(100) NOT NULL,
    department VARCHAR(500),
    active BOOLEAN NOT NULL DEFAULT TRUE,
    wechat_status INT,
    last_sync_time TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX IF NOT EXISTS idx_employee_active ON employee (active);
CREATE INDEX IF NOT EXISTS idx_employee_name ON employee (name);
CREATE INDEX IF NOT EXISTS idx_employee_active_name ON employee (active, name);

-- qr_agent：活码-员工关联
CREATE TABLE IF NOT EXISTS qr_agent (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    qr_code_id BIGINT NOT NULL,
    agent_userid VARCHAR(100) NOT NULL,
    role VARCHAR(20) NOT NULL DEFAULT 'receptionist'
        CHECK (role IN ('receptionist','service','dual')),
    daily_max INT NOT NULL DEFAULT 150,
    daily_current INT NOT NULL DEFAULT 0,
    service_daily_max INT,
    sort_order INT NOT NULL DEFAULT 0,
    status VARCHAR(20) NOT NULL DEFAULT 'active'
        CHECK (status IN ('active','full','removed','blocked')),
    replaced_by VARCHAR(100),
    is_temporary BOOLEAN NOT NULL DEFAULT FALSE,
    is_fallback BOOLEAN NOT NULL DEFAULT FALSE,
    last_reset_at TIMESTAMP,
    bind_target JSON,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    FOREIGN KEY (qr_code_id) REFERENCES qr_code(id) ON DELETE CASCADE,
    FOREIGN KEY (agent_userid) REFERENCES agent(userid)
);
CREATE INDEX IF NOT EXISTS idx_qr_agent_pair ON qr_agent (qr_code_id, agent_userid);
CREATE INDEX IF NOT EXISTS idx_qr_agent_status ON qr_agent (status);
CREATE INDEX IF NOT EXISTS idx_qr_agent_userid ON qr_agent (agent_userid);
CREATE INDEX IF NOT EXISTS idx_qr_agent_sort ON qr_agent (qr_code_id, sort_order);
CREATE INDEX IF NOT EXISTS idx_qr_agent_qr_status ON qr_agent (qr_code_id, status);
CREATE INDEX IF NOT EXISTS idx_agent_qr_status ON qr_agent (agent_userid, status);

-- global_agent_pool：全局员工池
CREATE TABLE IF NOT EXISTS global_agent_pool (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    agent_userid VARCHAR(100) NOT NULL UNIQUE,
    daily_max INT NOT NULL DEFAULT 150,
    daily_current INT NOT NULL DEFAULT 0,
    sort_order INT NOT NULL DEFAULT 0,
    department_id BIGINT,
    status VARCHAR(20) NOT NULL DEFAULT 'standby'
        CHECK (status IN ('standby','full','blocked')),
    last_reset_at TIMESTAMP,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    FOREIGN KEY (agent_userid) REFERENCES agent(userid)
);
CREATE INDEX IF NOT EXISTS idx_pool_status ON global_agent_pool (status);
CREATE INDEX IF NOT EXISTS idx_pool_sort ON global_agent_pool (sort_order);
CREATE INDEX IF NOT EXISTS idx_pool_status_sort ON global_agent_pool (status, sort_order);

-- pool_allowed_department：全局员工池部门准入白名单
CREATE TABLE IF NOT EXISTS pool_allowed_department (
    dept_id BIGINT PRIMARY KEY,
    dept_name VARCHAR(100) NOT NULL,
    created_by VARCHAR(100),
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX IF NOT EXISTS idx_allowed_dept_name ON pool_allowed_department (dept_name);

-- customer：客户
CREATE TABLE IF NOT EXISTS customer (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    external_userid VARCHAR(100) NOT NULL UNIQUE,
    name VARCHAR(200),
    avatar VARCHAR(500),
    type INT NOT NULL DEFAULT 1,
    unionid VARCHAR(100),
    added_agent VARCHAR(100),
    current_agent VARCHAR(100),
    source_qr_id BIGINT,
    school_id VARCHAR(50),
    status VARCHAR(20) NOT NULL DEFAULT 'active'
        CHECK (status IN ('active','deleted')),
    add_time TIMESTAMP,
    data_needs_repair BOOLEAN NOT NULL DEFAULT FALSE,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX IF NOT EXISTS idx_customer_euid ON customer (external_userid);
CREATE INDEX IF NOT EXISTS idx_customer_source_qr ON customer (source_qr_id);
CREATE INDEX IF NOT EXISTS idx_customer_agent ON customer (current_agent);
CREATE INDEX IF NOT EXISTS idx_customer_school ON customer (school_id);
CREATE INDEX IF NOT EXISTS idx_customer_add_time ON customer (add_time);
CREATE INDEX IF NOT EXISTS idx_customer_add_time_agent ON customer (add_time, added_agent);
CREATE INDEX IF NOT EXISTS idx_customer_add_time_qr ON customer (add_time, source_qr_id);
CREATE INDEX IF NOT EXISTS idx_customer_add_time_status ON customer (add_time, status);

-- tag：标签
CREATE TABLE IF NOT EXISTS tag (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    name VARCHAR(100) NOT NULL,
    type VARCHAR(20) NOT NULL DEFAULT 'manual'
        CHECK (type IN ('system','form','manual')),
    parent_id BIGINT,
    group_keyword VARCHAR(100) NOT NULL DEFAULT '',
    wecom_tag_id VARCHAR(50),
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    FOREIGN KEY (parent_id) REFERENCES tag(id),
    CONSTRAINT uk_tag_name_group UNIQUE (name, group_keyword)
);
CREATE INDEX IF NOT EXISTS idx_tag_type ON tag (type);

-- customer_tag：客户标签关联
CREATE TABLE IF NOT EXISTS customer_tag (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    customer_id BIGINT NOT NULL,
    tag_id BIGINT NOT NULL,
    source VARCHAR(20) NOT NULL DEFAULT 'system'
        CHECK (source IN ('system','form','manual')),
    tagged_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    FOREIGN KEY (customer_id) REFERENCES customer(id) ON DELETE CASCADE,
    FOREIGN KEY (tag_id) REFERENCES tag(id),
    CONSTRAINT uk_customer_tag UNIQUE (customer_id, tag_id)
);
CREATE INDEX IF NOT EXISTS idx_customer_tag_tag_id ON customer_tag (tag_id);

-- grade_tag_migration_progress：年级标签归并进度/报告表
CREATE TABLE IF NOT EXISTS grade_tag_migration_progress (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    customer_id BIGINT NOT NULL,
    external_userid VARCHAR(100),
    row_class VARCHAR(4) NOT NULL,
    local_tag_id BIGINT NOT NULL,
    local_tag_name VARCHAR(100),
    target_wecom_tag_id VARCHAR(50),
    target_tag_id BIGINT,
    action VARCHAR(40) NOT NULL,
    requires_review BOOLEAN NOT NULL DEFAULT FALSE,
    note VARCHAR(255),
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_gm_progress_item UNIQUE (customer_id, local_tag_id)
);
CREATE INDEX IF NOT EXISTS idx_gm_progress_class ON grade_tag_migration_progress (row_class, requires_review);

-- agent_alert：异常记录
CREATE TABLE IF NOT EXISTS agent_alert (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    agent_userid VARCHAR(100) NULL,
    alert_type VARCHAR(50) NOT NULL,
    severity VARCHAR(20) NOT NULL DEFAULT 'medium'
        CHECK (severity IN ('low','medium','high')),
    detail JSON,
    auto_action VARCHAR(20) DEFAULT 'none'
        CHECK (auto_action IN ('none','paused','removed','melted')),
    status VARCHAR(20) NOT NULL DEFAULT 'open'
        CHECK (status IN ('open','resolved','auto_resolved')),
    resolved_by VARCHAR(100),
    resolved_at TIMESTAMP,
    last_seen_at TIMESTAMP,
    occurrence_count INT NOT NULL DEFAULT 1,
    qr_code_id BIGINT,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX IF NOT EXISTS idx_type_status_key ON agent_alert (alert_type, status, agent_userid, qr_code_id);
CREATE INDEX IF NOT EXISTS idx_alert_agent_status ON agent_alert (agent_userid, status);
CREATE INDEX IF NOT EXISTS idx_alert_created ON agent_alert (created_at);
CREATE INDEX IF NOT EXISTS idx_alert_status_created ON agent_alert (status, created_at);
CREATE INDEX IF NOT EXISTS idx_alert_agent_type_status_created ON agent_alert (agent_userid, alert_type, status, created_at);
CREATE INDEX IF NOT EXISTS idx_alert_severity_created ON agent_alert (severity, created_at);
CREATE INDEX IF NOT EXISTS idx_alert_qr_code ON agent_alert (qr_code_id);

-- customer_transfer：继承记录
CREATE TABLE IF NOT EXISTS customer_transfer (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    customer_id BIGINT NOT NULL,
    from_userid VARCHAR(100) NOT NULL,
    to_userid VARCHAR(100) NOT NULL,
    qr_code_id BIGINT,
    transfer_time TIMESTAMP,
    confirm_time TIMESTAMP,
    status VARCHAR(20) NOT NULL DEFAULT 'pending_confirm'
        CHECK (status IN ('pending_confirm','confirmed','rejected','timeout','api_failed','retry_limit')),
    retry_count INT NOT NULL DEFAULT 0,
    poll_count INT NOT NULL DEFAULT 0,
    next_retry_at TIMESTAMP,
    fail_reason VARCHAR(500),
    form_filled_at_transfer BOOLEAN,
    note_sent BOOLEAN NOT NULL DEFAULT FALSE,
    greeting_sent BOOLEAN NOT NULL DEFAULT FALSE,
    greeting_permanent_fail BOOLEAN NOT NULL DEFAULT FALSE,
    greeting_type VARCHAR(20)
        CHECK (greeting_type IN ('filled','unfilled')),
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    version INT NOT NULL DEFAULT 0,
    FOREIGN KEY (customer_id) REFERENCES customer(id) ON DELETE CASCADE
);
CREATE INDEX IF NOT EXISTS idx_transfer_customer ON customer_transfer (customer_id);
CREATE INDEX IF NOT EXISTS idx_transfer_status ON customer_transfer (status);
CREATE INDEX IF NOT EXISTS idx_transfer_time ON customer_transfer (transfer_time);
CREATE INDEX IF NOT EXISTS idx_transfer_status_retry ON customer_transfer (status, retry_count);
CREATE INDEX IF NOT EXISTS idx_transfer_status_poll ON customer_transfer (status, poll_count);

-- daily_report：日报表
CREATE TABLE IF NOT EXISTS daily_report (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    date DATE NOT NULL UNIQUE,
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
    detail_json JSON,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);

-- operation_log：操作日志
CREATE TABLE IF NOT EXISTS operation_log (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    operator VARCHAR(100),
    action VARCHAR(100) NOT NULL,
    target_type VARCHAR(50),
    target_id VARCHAR(100),
    detail JSON,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX IF NOT EXISTS idx_oplog_created ON operation_log (created_at);
CREATE INDEX IF NOT EXISTS idx_oplog_target ON operation_log (target_type, target_id);
CREATE INDEX IF NOT EXISTS idx_operation_log_action_created ON operation_log (action, created_at);

-- users：系统用户
CREATE TABLE IF NOT EXISTS users (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    username VARCHAR(50) NOT NULL UNIQUE,
    password_hash VARCHAR(255) NOT NULL,
    display_name VARCHAR(100) NOT NULL,
    role VARCHAR(20) NOT NULL DEFAULT 'operator'
        CHECK (role IN ('admin','operator')),
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX IF NOT EXISTS idx_users_username ON users (username);
CREATE INDEX IF NOT EXISTS idx_users_enabled ON users (enabled);

-- qr_download_log：活码下载日志
CREATE TABLE IF NOT EXISTS qr_download_log (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    qr_code_id BIGINT NOT NULL,
    agent_userid VARCHAR(100) NOT NULL,
    downloaded_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    ip_address VARCHAR(50),
    FOREIGN KEY (qr_code_id) REFERENCES qr_code(id)
);
CREATE INDEX IF NOT EXISTS idx_dl_qrcode ON qr_download_log (qr_code_id);
CREATE INDEX IF NOT EXISTS idx_dl_userid ON qr_download_log (agent_userid);
CREATE INDEX IF NOT EXISTS idx_log_userid_downloaded ON qr_download_log (agent_userid, downloaded_at);

-- district_manager：区县负责人配置
CREATE TABLE IF NOT EXISTS district_manager (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    region_city VARCHAR(50) NOT NULL,
    region_district VARCHAR(50) NOT NULL,
    manager_userid VARCHAR(100) NOT NULL,
    manager_name VARCHAR(100) NOT NULL,
    qr_config_id VARCHAR(64),
    qr_url VARCHAR(512),
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_district UNIQUE (region_city, region_district)
);
CREATE INDEX IF NOT EXISTS idx_dm_city ON district_manager (region_city);

-- region_welcome_config：地区欢迎语与小程序卡配置
CREATE TABLE IF NOT EXISTS region_welcome_config (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    region_city VARCHAR(50) NOT NULL,
    region_district VARCHAR(50) NOT NULL,
    welcome_text VARCHAR(500),
    mp_appid VARCHAR(64),
    mp_page VARCHAR(512),
    mp_title VARCHAR(64),
    mp_cover_url VARCHAR(512),
    mp_cover_key VARCHAR(512),
    mp_pic_media_id VARCHAR(512),
    mp_media_uploaded_at TIMESTAMP,
    video_key VARCHAR(512),
    video_url VARCHAR(512),
    video_media_id VARCHAR(512),
    video_media_uploaded_at TIMESTAMP,
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX IF NOT EXISTS idx_rwc_city ON region_welcome_config (region_city);

-- region_welcome_config_school：地区欢迎语配置 ↔ 学校关联（一条配置可挂多校；无行=区县通用）
CREATE TABLE IF NOT EXISTS region_welcome_config_school (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    config_id BIGINT NOT NULL,
    school_id VARCHAR(64) NOT NULL,
    school_name VARCHAR(128) NOT NULL,
    CONSTRAINT uk_rwcs_school UNIQUE (school_id)
);
CREATE INDEX IF NOT EXISTS idx_rwcs_config ON region_welcome_config_school (config_id);

-- qr_rotate_log：活码轮换/扩容日志
CREATE TABLE IF NOT EXISTS qr_rotate_log (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    qr_code_id BIGINT NOT NULL,
    from_userid VARCHAR(100),
    to_userid VARCHAR(100),
    reason VARCHAR(500),
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    FOREIGN KEY (qr_code_id) REFERENCES qr_code(id)
);
CREATE INDEX IF NOT EXISTS idx_rotate_qrcode ON qr_rotate_log (qr_code_id);
CREATE INDEX IF NOT EXISTS idx_rotate_to_userid ON qr_rotate_log (to_userid);
CREATE INDEX IF NOT EXISTS idx_rotate_qrcode_created ON qr_rotate_log (qr_code_id, created_at);

-- school：学校主数据表
CREATE TABLE IF NOT EXISTS school (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    school_id VARCHAR(64) NOT NULL UNIQUE,
    school_name VARCHAR(128) NOT NULL,
    region_city VARCHAR(64) NOT NULL,
    region_district VARCHAR(64) NOT NULL,
    category_id BIGINT,
    has_qrcode BOOLEAN NOT NULL DEFAULT FALSE,
    deleted BOOLEAN NOT NULL DEFAULT FALSE,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX IF NOT EXISTS idx_school_city_district ON school (region_city, region_district);
CREATE INDEX IF NOT EXISTS idx_school_school_id ON school (school_id);
CREATE INDEX IF NOT EXISTS idx_school_deleted ON school (deleted);
CREATE INDEX IF NOT EXISTS idx_school_name ON school (school_name);

-- system_config：系统配置表
CREATE TABLE IF NOT EXISTS system_config (
    config_key VARCHAR(64) PRIMARY KEY,
    config_name VARCHAR(100) DEFAULT NULL,
    config_value TEXT,
    updated_at TIMESTAMP DEFAULT NULL
);

-- grade_textbook_cover：各年级语文课本封面图（图片版收集表单联动展示）
CREATE TABLE IF NOT EXISTS grade_textbook_cover (
    grade_name VARCHAR(50) PRIMARY KEY,
    image_url VARCHAR(500) NOT NULL,
    updated_at TIMESTAMP DEFAULT NULL
);

-- qr_access_log：活码访问日志表
CREATE TABLE IF NOT EXISTS qr_access_log (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    qr_code_id BIGINT,
    action VARCHAR(10) NOT NULL DEFAULT 'view'
        CHECK (action IN ('view','download')),
    channel VARCHAR(10) NOT NULL DEFAULT 'school'
        CHECK (channel IN ('employee','school')),
    user_identity VARCHAR(128),
    accessed_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    ip_address VARCHAR(45),
    user_agent VARCHAR(512)
);
CREATE INDEX IF NOT EXISTS idx_qal_qr_code ON qr_access_log (qr_code_id);
CREATE INDEX IF NOT EXISTS idx_qal_channel ON qr_access_log (channel);
CREATE INDEX IF NOT EXISTS idx_qal_accessed ON qr_access_log (accessed_at);
CREATE INDEX IF NOT EXISTS idx_qal_action ON qr_access_log (action);

-- 初始数据（测试用）
MERGE INTO system_config (config_key, config_name, config_value) KEY(config_key)
VALUES ('global_contact_name',               '全局联系人名称',         '火马客服'),
       ('global_contact_qr_config_id',       '全局联系人二维码配置ID', ''),
       ('global_contact_qr_url',             '全局联系人二维码URL',     ''),
       ('default_welcome_text',              '默认欢迎语',             '{{school_name}}家长您好～欢迎加入XX书店家校服务！'),
       ('transfer_greeting_enabled_default', '默认启用交接欢迎语',     'true'),
       ('transfer_filled_note_default',      '默认已填写客户备注',     '{{grade}}{{class}} | 孩子：{{child_name}} | 来源：{{school_name}}'),
       ('transfer_filled_greeting_default',  '默认已填写客户欢迎语',   '{{parent_name}}您好～我是{{school_name}}的专属服务老师{{teacher_name}}，以后孩子的学习资料和购书优惠都由我为您服务 📚'),
       ('transfer_unfilled_greeting_default','默认未填写客户欢迎语',   '{{parent_name}}您好～我是{{school_name}}的{{teacher_name}}！为了给您精准推荐适合孩子的学习资料和优惠，请先花30秒填写一下孩子信息哦👇 📚 {{form_link}}'),
       ('transfer_success_msg_default',      '默认转接成功通知',       '家长您好，已为您精准匹配到对应的服务专员，后续我的同事{{teacher_name}}将接替我的工作，继续为您服务。');

-- form_template：表单模板
CREATE TABLE IF NOT EXISTS form_template (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    name VARCHAR(100) NOT NULL UNIQUE,
    description VARCHAR(500),
    subtitle VARCHAR(200),
    card_title VARCHAR(100),
    card_desc VARCHAR(500),
    card_pic_url VARCHAR(500),
    fields JSON,
    tag_mapping JSON,
    remark_template VARCHAR(500),
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);

-- form_submission：表单提交记录
CREATE TABLE IF NOT EXISTS form_submission (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    form_template_id BIGINT NOT NULL,
    customer_id BIGINT NOT NULL,
    qr_code_id BIGINT,
    field_data JSON NOT NULL,
    school_name VARCHAR(100),
    tags_applied VARCHAR(500),
    remark_updated VARCHAR(500),
    submitted_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX IF NOT EXISTS idx_fs_customer ON form_submission (customer_id);
CREATE INDEX IF NOT EXISTS idx_fs_template ON form_submission (form_template_id);

-- qr_code_group：活码分组（教育联盟）
CREATE TABLE IF NOT EXISTS qr_code_group (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    name VARCHAR(100) NOT NULL,
    region_city VARCHAR(50),
    region_district VARCHAR(50) NOT NULL,
    group_type VARCHAR(20) NOT NULL DEFAULT 'alliance',
    default_welcome_text VARCHAR(500),
    default_form_template_id BIGINT,
    qr_code_id BIGINT UNIQUE,
    school_list VARCHAR(2000),
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);

-- school_category：学校分类表
CREATE TABLE IF NOT EXISTS school_category (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    name VARCHAR(100) NOT NULL,
    sort_order INT NOT NULL DEFAULT 0,
    default_welcome_text VARCHAR(500),
    default_form_template_id BIGINT,
    grade_stages VARCHAR(100),
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_category_name UNIQUE (name)
);

-- 默认分类
MERGE INTO school_category (name, sort_order) KEY(name) VALUES ('未分类', 0);

-- customer_deletion_event：客户删除关系事件表
CREATE TABLE IF NOT EXISTS customer_deletion_event (
    id              BIGINT AUTO_INCREMENT PRIMARY KEY,
    external_userid VARCHAR(100) NOT NULL,
    userid          VARCHAR(100) NOT NULL,
    direction       VARCHAR(30)  NOT NULL,
    source          VARCHAR(50),
    deleted_at      TIMESTAMP    NOT NULL,
    created_at      TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX IF NOT EXISTS idx_deletion_direction_time ON customer_deletion_event (direction, deleted_at);

-- customer_relation：客户-员工关系表
CREATE TABLE IF NOT EXISTS customer_relation (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    customer_id BIGINT NOT NULL,
    employee_userid VARCHAR(100) NOT NULL,
    qr_code_id BIGINT,
    school_id VARCHAR(50),
    add_time TIMESTAMP,
    status VARCHAR(20) NOT NULL DEFAULT 'active'
        CHECK (status IN ('active','removed')),
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_customer_employee UNIQUE (customer_id, employee_userid),
    FOREIGN KEY (customer_id) REFERENCES customer(id) ON DELETE CASCADE
);
CREATE INDEX IF NOT EXISTS idx_cr_employee ON customer_relation (employee_userid);
CREATE INDEX IF NOT EXISTS idx_cr_qr ON customer_relation (qr_code_id);
CREATE INDEX IF NOT EXISTS idx_cr_school ON customer_relation (school_id);
CREATE INDEX IF NOT EXISTS idx_cr_status ON customer_relation (status);

-- customer_transfer：复合索引 (customer_id, qr_code_id)
CREATE INDEX IF NOT EXISTS idx_transfer_customer_qr ON customer_transfer (customer_id, qr_code_id);

-- doc_template：文书模板
CREATE TABLE IF NOT EXISTS doc_template (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    name VARCHAR(100) NOT NULL,
    description VARCHAR(500),
    title VARCHAR(200) NOT NULL,
    subtitle VARCHAR(200),
    card_title VARCHAR(100),
    card_desc VARCHAR(500),
    card_pic_url VARCHAR(512),
    schema_json CLOB NOT NULL,
    footer_text VARCHAR(500),
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_doc_template_name UNIQUE (name)
);

-- doc_region_config：地区文书配置
CREATE TABLE IF NOT EXISTS doc_region_config (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    region_city VARCHAR(50) NOT NULL,
    region_district VARCHAR(50) NOT NULL,
    template_id BIGINT NOT NULL,
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    variables CLOB,
    welcome_text VARCHAR(500),
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_doc_region UNIQUE (region_city, region_district)
);
CREATE INDEX IF NOT EXISTS idx_doc_region_template ON doc_region_config (template_id);

-- school_supervision_phone：学校监督电话
CREATE TABLE IF NOT EXISTS school_supervision_phone (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    school_id VARCHAR(64) NOT NULL,
    phone VARCHAR(32),
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_school_phone_school UNIQUE (school_id)
);

-- doc_submission：文书提交记录
CREATE TABLE IF NOT EXISTS doc_submission (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    template_id BIGINT NOT NULL,
    region_city VARCHAR(50),
    region_district VARCHAR(50),
    customer_id BIGINT NOT NULL,
    qr_code_id BIGINT,
    school_id VARCHAR(64),
    school_name VARCHAR(128),
    grade VARCHAR(32),
    class_name VARCHAR(64),
    student_name_norm VARCHAR(100) NOT NULL,
    dedup_key VARCHAR(255) UNIQUE,
    field_data CLOB NOT NULL,
    template_snapshot CLOB NOT NULL,
    region_vars_snapshot CLOB NOT NULL,
    consent_text_snapshot VARCHAR(1000),
    signature_url VARCHAR(512),
    signature_key VARCHAR(512),
    pdf_url VARCHAR(512),
    pdf_key VARCHAR(512),
    view_token VARCHAR(64) NOT NULL UNIQUE,
    voided BOOLEAN NOT NULL DEFAULT FALSE,
    void_reason VARCHAR(200),
    voided_by VARCHAR(100),
    voided_at TIMESTAMP,
    submitted_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX IF NOT EXISTS idx_doc_sub_region_time ON doc_submission (region_city, region_district, submitted_at);
CREATE INDEX IF NOT EXISTS idx_doc_sub_class ON doc_submission (school_name, grade, class_name);
CREATE INDEX IF NOT EXISTS idx_doc_sub_student ON doc_submission (school_name, grade, class_name, student_name_norm);
CREATE INDEX IF NOT EXISTS idx_doc_sub_customer_qr ON doc_submission (customer_id, qr_code_id);
CREATE INDEX IF NOT EXISTS idx_doc_sub_template ON doc_submission (template_id);
