package com.bookstore.qrcode.repository;

import com.bookstore.qrcode.entity.RegionWelcomeConfig;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

/**
 * 地区欢迎语与小程序卡配置数据访问层。
 *
 * <p>提供对 region_welcome_config 表的 CRUD 与按城市、区县、启用状态的查询。</p>
 *
 * @author Bookstore Dev
 * @since 2026-12-01
 */
public interface RegionWelcomeConfigRepository extends JpaRepository<RegionWelcomeConfig, Long> {

    /**
     * 按城市和区县精确查找配置（不区分启用状态）。
     */
    Optional<RegionWelcomeConfig> findByRegionCityAndRegionDistrict(String regionCity, String regionDistrict);

    /**
     * 按城市和区县查找已启用的配置。
     */
    Optional<RegionWelcomeConfig> findByRegionCityAndRegionDistrictAndEnabledTrue(String regionCity, String regionDistrict);

    /**
     * 查询所有已启用的配置。
     */
    List<RegionWelcomeConfig> findByEnabledTrue();

    /**
     * 检查某城市和区县是否已存在配置。
     */
    boolean existsByRegionCityAndRegionDistrict(String regionCity, String regionDistrict);

    /**
     * 检查除指定 id 外是否已存在同城市、区县的配置（编辑时校验唯一性）。
     */
    boolean existsByRegionCityAndRegionDistrictAndIdNot(String regionCity, String regionDistrict, Long id);

    /**
     * 按城市、区县升序返回全部配置。
     */
    List<RegionWelcomeConfig> findAllByOrderByRegionCityAscRegionDistrictAsc();
}
