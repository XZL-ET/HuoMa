package com.bookstore.qrcode.repository;

import com.bookstore.qrcode.entity.RegionWelcomeConfig;
import com.bookstore.qrcode.integration.BaseIntegrationTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * RegionWelcomeConfigRepository 数据访问测试。
 *
 * <p>覆盖城市+区县唯一约束、启用状态过滤与基本查询。</p>
 *
 * @author Bookstore Dev
 * @since 2026-12-01
 */
class RegionWelcomeConfigRepositoryTest extends BaseIntegrationTest {

    @Autowired
    private RegionWelcomeConfigRepository repo;

    @BeforeEach
    void cleanTable() {
        repo.deleteAll();
    }

    @Test
    @DisplayName("城市+区县重复时唯一约束拒绝插入")
    void duplicateCityDistrictIsRejectedByUniqueConstraint() {
        repo.save(RegionWelcomeConfig.builder()
                .regionCity("佛山市").regionDistrict("禅城区").enabled(true).build());
        assertThrows(DataIntegrityViolationException.class,
                () -> repo.saveAndFlush(RegionWelcomeConfig.builder()
                        .regionCity("佛山市").regionDistrict("禅城区").enabled(true).build()));
    }

    @Test
    @DisplayName("禁用记录不会被启用查询返回")
    void disabledRowIsNotReturnedByEnabledLookup() {
        repo.save(RegionWelcomeConfig.builder()
                .regionCity("佛山市").regionDistrict("南海区").schoolId("").enabled(false).build());
        assertThat(repo.findByRegionCityAndRegionDistrictAndSchoolIdAndEnabledTrue("佛山市", "南海区", ""))
                .isEmpty();
    }

    @Test
    @DisplayName("启用记录可被启用查询命中")
    void enabledRowIsReturnedByEnabledLookup() {
        repo.save(RegionWelcomeConfig.builder()
                .regionCity("佛山市").regionDistrict("顺德区").schoolId("").enabled(true)
                .welcomeText("欢迎").build());
        assertThat(repo.findByRegionCityAndRegionDistrictAndSchoolIdAndEnabledTrue("佛山市", "顺德区", ""))
                .isPresent()
                .get()
                .extracting(RegionWelcomeConfig::getWelcomeText)
                .isEqualTo("欢迎");
    }

    @Test
    @DisplayName("exists 系列方法按城市+区县+学校判断")
    void existsLookups() {
        RegionWelcomeConfig saved = repo.save(RegionWelcomeConfig.builder()
                .regionCity("广州市").regionDistrict("天河区").schoolId("").enabled(true).build());
        assertThat(repo.existsByRegionCityAndRegionDistrictAndSchoolId("广州市", "天河区", "")).isTrue();
        assertThat(repo.existsByRegionCityAndRegionDistrictAndSchoolId("广州市", "越秀区", "")).isFalse();
        assertThat(repo.existsByRegionCityAndRegionDistrictAndSchoolIdAndIdNot(
                "广州市", "天河区", "", saved.getId())).isFalse();
        assertThat(repo.existsByRegionCityAndRegionDistrictAndSchoolIdAndIdNot(
                "广州市", "天河区", "", -1L)).isTrue();
    }

    @Test
    @DisplayName("同区县不同学校可各存一行；同区县两条通用行(空学校)被拒绝")
    void schoolScopeUniqueness() {
        repo.save(RegionWelcomeConfig.builder()
                .regionCity("佛山市").regionDistrict("禅城区").schoolId("").enabled(true).build());
        // 同区县 + 不同学校 → 允许
        repo.saveAndFlush(RegionWelcomeConfig.builder()
                .regionCity("佛山市").regionDistrict("禅城区").schoolId("SCH-A")
                .schoolName("A校").enabled(true).build());
        // 同区县 + 空学校再存一条 → 唯一键拒绝
        assertThrows(DataIntegrityViolationException.class, () -> repo.saveAndFlush(
                RegionWelcomeConfig.builder()
                        .regionCity("佛山市").regionDistrict("禅城区").schoolId("").enabled(true).build()));
    }

    @Test
    @DisplayName("学校行按 schoolId 查询命中启用项；区县行按空 schoolId 命中")
    void schoolAndDistrictLookups() {
        repo.save(RegionWelcomeConfig.builder()
                .regionCity("佛山市").regionDistrict("禅城区").schoolId("").welcomeText("区县").enabled(true).build());
        repo.save(RegionWelcomeConfig.builder()
                .regionCity("佛山市").regionDistrict("禅城区").schoolId("SCH-A").schoolName("A校")
                .welcomeText("A校文案").enabled(true).build());

        assertThat(repo.findBySchoolIdAndEnabledTrue("SCH-A")).isPresent();
        assertThat(repo.findByRegionCityAndRegionDistrictAndSchoolIdAndEnabledTrue("佛山市", "禅城区", ""))
                .get().extracting(RegionWelcomeConfig::getWelcomeText).isEqualTo("区县");
        assertThat(repo.existsBySchoolId("SCH-A")).isTrue();
        assertThat(repo.existsBySchoolId("SCH-Z")).isFalse();
    }

    @Test
    @DisplayName("列表查询按城市、区县升序返回")
    void orderedAndEnabledList() {
        repo.save(RegionWelcomeConfig.builder()
                .regionCity("珠海市").regionDistrict("香洲区").enabled(true).build());
        repo.save(RegionWelcomeConfig.builder()
                .regionCity("东莞市").regionDistrict("南城区").enabled(true).build());
        repo.save(RegionWelcomeConfig.builder()
                .regionCity("中山市").regionDistrict("石岐区").enabled(false).build());

        List<RegionWelcomeConfig> ordered = repo.findAllByOrderByRegionCityAscRegionDistrictAsc();
        assertThat(ordered).extracting(RegionWelcomeConfig::getRegionCity)
                .containsExactly("东莞市", "中山市", "珠海市");

        assertThat(repo.findByEnabledTrue()).hasSize(2);
    }
}
