package com.bookstore.qrcode.entity;

import jakarta.persistence.*;
import lombok.*;
import java.time.LocalDateTime;

/**
 * 学校监督电话实体：独立于 school 主数据，避免被学校导入覆盖。
 *
 * <p>缺失时 PDF/H5 显示「—」。</p>
 *
 * @author Bookstore Dev
 * @since 2026-12-03
 */
@Entity
@Table(name = "school_supervision_phone")
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class SchoolSupervisionPhone {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** 学校业务 ID，唯一 */
    @Column(name = "school_id", nullable = false, length = 64)
    private String schoolId;

    /** 学校监督电话，运营手填 */
    @Column(length = 32)
    private String phone;

    @Column(name = "updated_at")
    private LocalDateTime updatedAt;

    @PrePersist
    void prePersist() {
        updatedAt = LocalDateTime.now();
    }

    @PreUpdate
    void preUpdate() {
        updatedAt = LocalDateTime.now();
    }
}
