package com.bookstore.qrcode.repository;

import com.bookstore.qrcode.entity.RegionWelcomeConfig;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

/**
 * 地区欢迎语与小程序卡配置数据访问层。
 *
 * <p>学校作用域通过 {@link RegionWelcomeConfigSchoolRepository} 子表维护：
 * 一条配置挂 0 所学校为「区县通用」，挂 ≥1 所为这些学校专属。</p>
 *
 * @author Bookstore Dev
 * @since 2026-12-01
 */
public interface RegionWelcomeConfigRepository extends JpaRepository<RegionWelcomeConfig, Long> {

    /**
     * 查询所有已启用的配置。
     */
    List<RegionWelcomeConfig> findByEnabledTrue();

    /**
     * 按城市、区县升序返回全部配置。
     */
    List<RegionWelcomeConfig> findAllByOrderByRegionCityAscRegionDistrictAsc();

    /**
     * 查某城市 + 区县下已启用的「区县通用」配置（不挂任何学校行）。
     *
     * <p>理论上至多一条，返回 List 以避免多行时抛 {@code NonUniqueResultException}。</p>
     */
    @Query("SELECT c FROM RegionWelcomeConfig c WHERE c.regionCity = :city "
         + "AND c.regionDistrict = :district AND c.enabled = true "
         + "AND c.id NOT IN (SELECT cs.configId FROM RegionWelcomeConfigSchool cs)")
    List<RegionWelcomeConfig> findDistrictGenericEnabled(@Param("city") String city,
                                                         @Param("district") String district);

    /**
     * 查某学校关联的已启用配置（school_id 全局唯一，至多一条）。
     */
    @Query("SELECT c FROM RegionWelcomeConfig c, RegionWelcomeConfigSchool cs "
         + "WHERE cs.configId = c.id AND cs.schoolId = :schoolId AND c.enabled = true")
    List<RegionWelcomeConfig> findEnabledBySchoolId(@Param("schoolId") String schoolId);

    /**
     * 统计某城市 + 区县下「区县通用」配置数量（不挂任何学校行）。
     *
     * @param excludeId 编辑时排除自身，新建传 null
     */
    @Query("SELECT COUNT(c) FROM RegionWelcomeConfig c WHERE c.regionCity = :city "
         + "AND c.regionDistrict = :district "
         + "AND (:excludeId IS NULL OR c.id <> :excludeId) "
         + "AND c.id NOT IN (SELECT cs.configId FROM RegionWelcomeConfigSchool cs)")
    long countDistrictGeneric(@Param("city") String city,
                              @Param("district") String district,
                              @Param("excludeId") Long excludeId);
}
