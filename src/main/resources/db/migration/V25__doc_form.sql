-- 地区文书表单：模板、地区配置、学校监督电话、提交记录

CREATE TABLE IF NOT EXISTS doc_template (
    id              BIGINT AUTO_INCREMENT PRIMARY KEY,
    name            VARCHAR(100) NOT NULL COMMENT '模板名，唯一',
    description     VARCHAR(500) COMMENT '后台说明',
    title           VARCHAR(200) NOT NULL COMMENT '文书标题（PDF/H5 顶部）',
    subtitle        VARCHAR(200) COMMENT 'H5 副标题',
    card_title      VARCHAR(100) COMMENT '企微卡片标题，空则用默认',
    card_desc       VARCHAR(500) COMMENT '企微卡片描述，空则用默认',
    card_pic_url    VARCHAR(512) COMMENT '卡片图，可空',
    schema_json     JSON         NOT NULL COMMENT '分节与块定义',
    footer_text     VARCHAR(500) COMMENT 'PDF 落款/页脚',
    created_at      DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at      DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_doc_template_name (name)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='文书模板';

CREATE TABLE IF NOT EXISTS doc_region_config (
    id              BIGINT AUTO_INCREMENT PRIMARY KEY,
    region_city     VARCHAR(50)  NOT NULL COMMENT '市州',
    region_district VARCHAR(50)  NOT NULL COMMENT '区县（门店单元，语义同活码）',
    template_id     BIGINT       NOT NULL COMMENT '绑定的文书模板',
    enabled         BOOLEAN      NOT NULL DEFAULT TRUE COMMENT '启用开关',
    variables       JSON         COMMENT '模板声明的地区变量',
    created_at      DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at      DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_doc_region (region_city, region_district),
    KEY idx_doc_region_template (template_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='地区文书配置';

CREATE TABLE IF NOT EXISTS school_supervision_phone (
    id          BIGINT AUTO_INCREMENT PRIMARY KEY,
    school_id   VARCHAR(64) NOT NULL COMMENT '学校业务 ID，唯一',
    phone       VARCHAR(32) COMMENT '学校监督电话',
    updated_at  DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_school_phone_school (school_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='学校监督电话';

CREATE TABLE IF NOT EXISTS doc_submission (
    id                    BIGINT AUTO_INCREMENT PRIMARY KEY,
    template_id           BIGINT       NOT NULL COMMENT '提交时的模板',
    region_city           VARCHAR(50) COMMENT '冗余地区市州',
    region_district       VARCHAR(50) COMMENT '冗余地区区县',
    customer_id           BIGINT       NOT NULL COMMENT '客户',
    qr_code_id            BIGINT COMMENT '活码',
    school_id             VARCHAR(64) COMMENT '标准维度：学校 ID',
    school_name           VARCHAR(128) COMMENT '标准维度：学校名',
    grade                 VARCHAR(32) COMMENT '标准维度：年级',
    class_name            VARCHAR(64) COMMENT '标准维度：班级',
    student_name_norm     VARCHAR(100) NOT NULL COMMENT '规范化学生姓名（去空白、全角转半角）',
    dedup_key             VARCHAR(255) NULL COMMENT '有效去重键 customerId:qrId:studentNameNorm，作废置 NULL',
    field_data            JSON         NOT NULL COMMENT '字段答案与只读值快照',
    template_snapshot     JSON         NOT NULL COMMENT '提交时模板 schema 快照',
    region_vars_snapshot  JSON         NOT NULL COMMENT '提交时地区变量快照',
    consent_text_snapshot VARCHAR(1000) COMMENT '提交时展示的同意勾选文案',
    signature_url         VARCHAR(512) COMMENT '签字图访问地址',
    signature_key         VARCHAR(512) COMMENT '签字图存储键',
    pdf_url               VARCHAR(512) COMMENT '成稿 PDF 访问地址',
    pdf_key               VARCHAR(512) COMMENT '成稿 PDF 存储键',
    view_token            VARCHAR(64)  NOT NULL COMMENT '家长查看成稿的不可猜令牌',
    voided                BOOLEAN      NOT NULL DEFAULT FALSE COMMENT '作废标记',
    void_reason           VARCHAR(200) COMMENT '作废原因',
    voided_by             VARCHAR(100) COMMENT '作废操作人',
    voided_at             DATETIME COMMENT '作废时间',
    submitted_at          DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '提交时间',
    UNIQUE KEY uk_doc_dedup (dedup_key),
    UNIQUE KEY uk_doc_view_token (view_token),
    KEY idx_doc_sub_region_time (region_city, region_district, submitted_at),
    KEY idx_doc_sub_class (school_name, grade, class_name),
    KEY idx_doc_sub_student (school_name, grade, class_name, student_name_norm),
    KEY idx_doc_sub_customer_qr (customer_id, qr_code_id),
    KEY idx_doc_sub_template (template_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='文书提交记录';
