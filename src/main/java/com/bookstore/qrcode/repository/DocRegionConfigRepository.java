package com.bookstore.qrcode.repository;

import com.bookstore.qrcode.entity.DocRegionConfig;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

/**
 * 地区文书配置数据访问层。
 *
 * @author Bookstore Dev
 * @since 2026-12-03
 */
public interface DocRegionConfigRepository extends JpaRepository<DocRegionConfig, Long> {

    /** 按城市和区县精确查找配置（不区分启用状态）。 */
    Optional<DocRegionConfig> findByRegionCityAndRegionDistrict(String regionCity, String regionDistrict);

    /** 按城市和区县查找已启用的配置。 */
    Optional<DocRegionConfig> findByRegionCityAndRegionDistrictAndEnabledTrue(String regionCity, String regionDistrict);

    /** 除指定 id 外是否已存在同城市、区县的配置（编辑时校验唯一性）。 */
    boolean existsByRegionCityAndRegionDistrictAndIdNot(String regionCity, String regionDistrict, Long id);

    /** 是否存在绑定了指定模板的地区配置（模板被引用禁删校验）。 */
    boolean existsByTemplateId(Long templateId);

    /** 按城市、区县升序返回全部配置。 */
    List<DocRegionConfig> findAllByOrderByRegionCityAscRegionDistrictAsc();
}
