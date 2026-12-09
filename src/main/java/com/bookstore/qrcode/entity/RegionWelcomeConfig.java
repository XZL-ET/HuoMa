package com.bookstore.qrcode.entity;

import jakarta.persistence.*;
import lombok.*;
import java.time.LocalDateTime;

/**
 * 地区欢迎语与小程序卡配置实体。
 * <p>
 * 城市 + 区县 唯一确定一条「区县」配置，用于在客户加好友时按地区覆盖欢迎语，
 * 并可附带一张企微小程序卡片（含封面素材 media_id）。
 * 学校专属配置通过 {@link RegionWelcomeConfigSchool} 子表挂接：一条配置可关联多所学校，
 * 不挂任何学校即为区县通用配置。
 * </p>
 *
 * @author Bookstore Dev
 * @since 2026-12-01
 */
@Entity
@Table(name = "region_welcome_config")
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class RegionWelcomeConfig {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** 城市 */
    @Column(name = "region_city", nullable = false, length = 50)
    private String regionCity;

    /** 区县 */
    @Column(name = "region_district", nullable = false, length = 50)
    private String regionDistrict;

    /** 覆盖用欢迎语文案 */
    @Column(name = "welcome_text", length = 500)
    private String welcomeText;

    /** 小程序 appid */
    @Column(name = "mp_appid", length = 64)
    private String mpAppid;

    /** 小程序落地页 */
    @Column(name = "mp_page", length = 512)
    private String mpPage;

    /** 小程序卡标题 */
    @Column(name = "mp_title", length = 64)
    private String mpTitle;

    /** 封面访问地址 */
    @Column(name = "mp_cover_url", length = 512)
    private String mpCoverUrl;

    /** 封面存储键 */
    @Column(name = "mp_cover_key", length = 512)
    private String mpCoverKey;

    /** 企微临时素材 media_id */
    @Column(name = "mp_pic_media_id", length = 512)
    private String mpPicMediaId;

    /** 素材上传时间 */
    @Column(name = "mp_media_uploaded_at")
    private LocalDateTime mpMediaUploadedAt;

    /** 视频存储键 */
    @Column(name = "video_key", length = 512)
    private String videoKey;

    /** 视频访问地址 */
    @Column(name = "video_url", length = 512)
    private String videoUrl;

    /** 企微临时素材 media_id（视频） */
    @Column(name = "video_media_id", length = 512)
    private String videoMediaId;

    /** 视频素材上传时间 */
    @Column(name = "video_media_uploaded_at")
    private LocalDateTime videoMediaUploadedAt;

    /** 启用开关 */
    @Column(name = "enabled", nullable = false)
    private Boolean enabled;

    /** 创建时间 */
    @Column(name = "created_at", updatable = false)
    private LocalDateTime createdAt;

    /** 更新时间 */
    @Column(name = "updated_at")
    private LocalDateTime updatedAt;

    @PrePersist
    void prePersist() {
        createdAt = LocalDateTime.now();
        updatedAt = LocalDateTime.now();
        if (enabled == null) {
            enabled = Boolean.TRUE;
        }
    }

    @PreUpdate
    void preUpdate() {
        updatedAt = LocalDateTime.now();
    }
}
