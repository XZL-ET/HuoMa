package com.bookstore.qrcode.entity;

import jakarta.persistence.*;
import lombok.*;
import java.time.LocalDateTime;

/**
 * 文书模板实体：可复用的一份单据定义（标题、分节、块）。
 *
 * <p>模板被地区配置引用时禁止删除；字段结构与 spec「数据模型」一致。</p>
 *
 * @author Bookstore Dev
 * @since 2026-12-03
 */
@Entity
@Table(name = "doc_template")
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class DocTemplate {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** 模板名，唯一 */
    @Column(nullable = false, length = 100)
    private String name;

    /** 后台说明 */
    @Column(length = 500)
    private String description;

    /** 文书标题（PDF/H5 顶部） */
    @Column(nullable = false, length = 200)
    private String title;

    /** H5 副标题 */
    @Column(length = 200)
    private String subtitle;

    /** 企微卡片标题，空则用默认 */
    @Column(name = "card_title", length = 100)
    private String cardTitle;

    /** 企微卡片描述，空则用默认 */
    @Column(name = "card_desc", length = 500)
    private String cardDesc;

    /** 卡片图，可空 */
    @Column(name = "card_pic_url", length = 512)
    private String cardPicUrl;

    /** 分节与块定义（JSON） */
    @Column(name = "schema_json", columnDefinition = "JSON", nullable = false)
    private String schemaJson;

    /** PDF 落款/页脚 */
    @Column(name = "footer_text", length = 500)
    private String footerText;

    @Column(name = "created_at", updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at")
    private LocalDateTime updatedAt;

    @PrePersist
    void prePersist() {
        createdAt = LocalDateTime.now();
        updatedAt = LocalDateTime.now();
    }

    @PreUpdate
    void preUpdate() {
        updatedAt = LocalDateTime.now();
    }
}
