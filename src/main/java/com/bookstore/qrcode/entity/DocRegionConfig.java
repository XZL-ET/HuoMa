package com.bookstore.qrcode.entity;

import jakarta.persistence.*;
import lombok.*;
import java.time.LocalDateTime;

/**
 * 地区文书配置实体：市 + 区县唯一确定一条配置，绑定模板并保存地区变量与启用开关。
 *
 * <p>无行或 enabled=false 表示该地区不启用文书表单。</p>
 *
 * @author Bookstore Dev
 * @since 2026-12-03
 */
@Entity
@Table(name = "doc_region_config")
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class DocRegionConfig {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** 市州 */
    @Column(name = "region_city", nullable = false, length = 50)
    private String regionCity;

    /** 区县（门店单元，语义同活码） */
    @Column(name = "region_district", nullable = false, length = 50)
    private String regionDistrict;

    /** 绑定的文书模板 */
    @Column(name = "template_id", nullable = false)
    private Long templateId;

    /** 启用开关 */
    @Builder.Default
    @Column(nullable = false)
    private Boolean enabled = true;

    /** 模板声明的地区变量（JSON） */
    @Column(columnDefinition = "JSON")
    private String variables;

    /** 加好友欢迎语；null 表示沿用现有继承链 */
    @Column(name = "welcome_text", length = 500)
    private String welcomeText;

    @Column(name = "created_at", updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at")
    private LocalDateTime updatedAt;

    @PrePersist
    void prePersist() {
        createdAt = LocalDateTime.now();
        updatedAt = LocalDateTime.now();
        if (enabled == null) enabled = Boolean.TRUE;
    }

    @PreUpdate
    void preUpdate() {
        updatedAt = LocalDateTime.now();
    }
}
