package com.bookstore.qrcode.repository;

import com.bookstore.qrcode.entity.RegionWelcomeConfigSchool;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.List;

/**
 * 地区欢迎语配置 ↔ 学校 关联数据访问层。
 *
 * @author Bookstore Dev
 * @since 2026-12-09
 */
public interface RegionWelcomeConfigSchoolRepository extends JpaRepository<RegionWelcomeConfigSchool, Long> {

    /** 某条配置下的全部学校行。 */
    List<RegionWelcomeConfigSchool> findByConfigId(Long configId);

    /** 批量取多条配置的学校行（列表页一次装配）。 */
    List<RegionWelcomeConfigSchool> findByConfigIdIn(Collection<Long> configIds);

    /** 学校是否已被某条配置占用（全局唯一）。 */
    boolean existsBySchoolId(String schoolId);

    /** 除指定配置外，学校是否已被占用（编辑时排除自身）。 */
    boolean existsBySchoolIdAndConfigIdNot(String schoolId, Long configId);

    /** 删除某条配置下的全部学校行。 */
    @Transactional
    void deleteByConfigId(Long configId);
}
