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
     * 按学校ID查找已启用的配置（学校作用域，跨区县唯一）。
     */
    Optional<RegionWelcomeConfig> findBySchoolIdAndEnabledTrue(String schoolId);

    /**
     * 按城市、区县和学校ID查找已启用的配置（schoolId 传空串表示区县通用）。
     */
    Optional<RegionWelcomeConfig> findByRegionCityAndRegionDistrictAndSchoolIdAndEnabledTrue(
            String regionCity, String regionDistrict, String schoolId);

    /**
     * 查询所有已启用的配置。
     */
    List<RegionWelcomeConfig> findByEnabledTrue();

    /**
     * 检查某学校ID是否已存在配置。
     */
    boolean existsBySchoolId(String schoolId);

    /**
     * 检查除指定 id 外是否已存在同学校ID的配置（编辑时校验唯一性）。
     */
    boolean existsBySchoolIdAndIdNot(String schoolId, Long id);

    /**
     * 检查某城市、区县、学校组合是否已存在配置。
     */
    boolean existsByRegionCityAndRegionDistrictAndSchoolId(
            String regionCity, String regionDistrict, String schoolId);

    /**
     * 检查除指定 id 外是否已存在同城市、区县、学校的配置（编辑时校验唯一性）。
     */
    boolean existsByRegionCityAndRegionDistrictAndSchoolIdAndIdNot(
            String regionCity, String regionDistrict, String schoolId, Long id);

    /**
     * 按城市、区县升序返回全部配置。
     */
    List<RegionWelcomeConfig> findAllByOrderByRegionCityAscRegionDistrictAsc();

    // 临时保留，Task 2 迁移后删除

    /**
     * 按城市、区县查找已启用的配置（临时保留，Task 2 迁移后删除）。
     */
    Optional<RegionWelcomeConfig> findByRegionCityAndRegionDistrictAndEnabledTrue(
            String regionCity, String regionDistrict);

    /**
     * 检查某城市、区县是否已存在配置（临时保留，Task 2 迁移后删除）。
     */
    boolean existsByRegionCityAndRegionDistrict(String regionCity, String regionDistrict);

    /**
     * 检查除指定 id 外是否已存在同城市、区县的配置（临时保留，Task 2 迁移后删除）。
     */
    boolean existsByRegionCityAndRegionDistrictAndIdNot(String regionCity, String regionDistrict, Long id);
}
