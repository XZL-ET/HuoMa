package com.bookstore.qrcode.entity;

import jakarta.persistence.*;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 地区欢迎语配置 ↔ 学校 的关联行。
 *
 * <p>一条 {@link RegionWelcomeConfig} 可关联多所学校；某校至多隶属一条配置
 * （{@code school_id} 全局唯一）。配置不挂任何学校行即「区县通用」。</p>
 *
 * @author Bookstore Dev
 * @since 2026-12-09
 */
@Entity
@Table(name = "region_welcome_config_school",
    uniqueConstraints = @UniqueConstraint(name = "uk_rwcs_school", columnNames = "school_id"))
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class RegionWelcomeConfigSchool {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** 所属地区欢迎语配置 ID */
    @Column(name = "config_id", nullable = false)
    private Long configId;

    /** 学校ID（全局唯一） */
    @Column(name = "school_id", nullable = false, length = 64)
    private String schoolId;

    /** 学校名称（仅展示） */
    @Column(name = "school_name", nullable = false, length = 128)
    private String schoolName;
}
