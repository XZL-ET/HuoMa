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
                .regionCity("佛山市").regionDistrict("南海区").enabled(false).build());
        assertThat(repo.findByRegionCityAndRegionDistrictAndEnabledTrue("佛山市", "南海区")).isEmpty();
    }

    @Test
    @DisplayName("启用记录可被启用查询命中")
    void enabledRowIsReturnedByEnabledLookup() {
        repo.save(RegionWelcomeConfig.builder()
                .regionCity("佛山市").regionDistrict("顺德区").enabled(true)
                .welcomeText("欢迎").build());
        assertThat(repo.findByRegionCityAndRegionDistrictAndEnabledTrue("佛山市", "顺德区"))
                .isPresent()
                .get()
                .extracting(RegionWelcomeConfig::getWelcomeText)
                .isEqualTo("欢迎");
    }

    @Test
    @DisplayName("exists 系列方法按城市+区县判断")
    void existsLookups() {
        RegionWelcomeConfig saved = repo.save(RegionWelcomeConfig.builder()
                .regionCity("广州市").regionDistrict("天河区").enabled(true).build());
        assertThat(repo.existsByRegionCityAndRegionDistrict("广州市", "天河区")).isTrue();
        assertThat(repo.existsByRegionCityAndRegionDistrict("广州市", "越秀区")).isFalse();
        assertThat(repo.existsByRegionCityAndRegionDistrictAndIdNot("广州市", "天河区", saved.getId())).isFalse();
        assertThat(repo.existsByRegionCityAndRegionDistrictAndIdNot("广州市", "天河区", -1L)).isTrue();
    }

    @Test
    @DisplayName("按城市+区县取任意记录（含禁用）")
    void findByCityAndDistrictRegardlessOfEnabled() {
        repo.save(RegionWelcomeConfig.builder()
                .regionCity("深圳市").regionDistrict("南山区").enabled(false).build());
        assertThat(repo.findByRegionCityAndRegionDistrict("深圳市", "南山区")).isPresent();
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
