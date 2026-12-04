package com.bookstore.qrcode.entity;

import jakarta.persistence.*;
import lombok.*;
import java.time.LocalDateTime;

/**
 * 文书提交实体：一份已签署记录，含结构化维度、字段答案、签字图与生成的 PDF。
 *
 * <p>去重语义：同一客户 + 同一活码 + 同一规范化学生姓名只允许一份有效提交；
 * dedup_key 可空唯一，作废时置 NULL 以便重新签署（MySQL/H2 唯一索引允许多个 NULL）。</p>
 *
 * @author Bookstore Dev
 * @since 2026-12-03
 */
@Entity
@Table(name = "doc_submission")
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class DocSubmission {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** 提交时的模板 */
    @Column(name = "template_id", nullable = false)
    private Long templateId;

    /** 冗余地区市州，便于筛选 */
    @Column(name = "region_city", length = 50)
    private String regionCity;

    /** 冗余地区区县，便于筛选 */
    @Column(name = "region_district", length = 50)
    private String regionDistrict;

    /** 客户 */
    @Column(name = "customer_id", nullable = false)
    private Long customerId;

    /** 活码 */
    @Column(name = "qr_code_id")
    private Long qrCodeId;

    /** 标准维度：学校 ID */
    @Column(name = "school_id", length = 64)
    private String schoolId;

    /** 标准维度：学校名 */
    @Column(name = "school_name", length = 128)
    private String schoolName;

    /** 标准维度：年级 */
    @Column(length = 32)
    private String grade;

    /** 标准维度：班级 */
    @Column(name = "class_name", length = 64)
    private String className;

    /** 规范化学生姓名（去空白、全角转半角），用于去重与重复排查 */
    @Column(name = "student_name_norm", nullable = false, length = 100)
    private String studentNameNorm;

    /** 有效去重键 customerId:qrId:studentNameNorm，唯一索引；作废时置 NULL */
    @Column(name = "dedup_key", length = 255)
    private String dedupKey;

    /** 全部字段答案 + 已解析的只读值快照（JSON） */
    @Column(name = "field_data", columnDefinition = "JSON", nullable = false)
    private String fieldData;

    /** 提交时的模板 schema 快照（JSON） */
    @Column(name = "template_snapshot", columnDefinition = "JSON", nullable = false)
    private String templateSnapshot;

    /** 提交时的地区变量快照（JSON） */
    @Column(name = "region_vars_snapshot", columnDefinition = "JSON", nullable = false)
    private String regionVarsSnapshot;

    /** 提交时展示的同意勾选文案 */
    @Column(name = "consent_text_snapshot", length = 1000)
    private String consentTextSnapshot;

    /** 签字图访问地址 */
    @Column(name = "signature_url", length = 512)
    private String signatureUrl;

    /** 签字图存储键 */
    @Column(name = "signature_key", length = 512)
    private String signatureKey;

    /** 成稿 PDF 访问地址 */
    @Column(name = "pdf_url", length = 512)
    private String pdfUrl;

    /** 成稿 PDF 存储键 */
    @Column(name = "pdf_key", length = 512)
    private String pdfKey;

    /** 家长查看成稿的不可猜令牌 */
    @Column(name = "view_token", nullable = false, length = 64)
    private String viewToken;

    /** 作废标记；统计/导出只取 voided=false */
    @Builder.Default
    @Column(nullable = false)
    private Boolean voided = false;

    /** 作废原因 */
    @Column(name = "void_reason", length = 200)
    private String voidReason;

    /** 作废操作人 */
    @Column(name = "voided_by", length = 100)
    private String voidedBy;

    /** 作废时间 */
    @Column(name = "voided_at")
    private LocalDateTime voidedAt;

    /** 提交时间 */
    @Column(name = "submitted_at", nullable = false)
    private LocalDateTime submittedAt;

    @PrePersist
    void prePersist() {
        if (submittedAt == null) submittedAt = LocalDateTime.now();
        if (voided == null) voided = Boolean.FALSE;
    }
}
