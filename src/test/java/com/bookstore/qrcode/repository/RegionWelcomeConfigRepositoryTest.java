package com.bookstore.qrcode.repository;

import com.bookstore.qrcode.entity.RegionWelcomeConfig;
import com.bookstore.qrcode.entity.RegionWelcomeConfigSchool;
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
 * <p>覆盖学校作用域子表查询、区县通用唯一、启用状态过滤与基本查询。
 * 「同一区县可有区县通用 + 若干学校专属配置」由子表行数（0 vs ≥1）表达。</p>
 *
 * @author Bookstore Dev
 * @since 2026-12-01
 */
class RegionWelcomeConfigRepositoryTest extends BaseIntegrationTest {

    @Autowired
    private RegionWelcomeConfigRepository repo;

    @Autowired
    private RegionWelcomeConfigSchoolRepository linkRepo;

    @BeforeEach
    void cleanTable() {
        linkRepo.deleteAll();
        repo.deleteAll();
    }

    private RegionWelcomeConfig saveConfig(String city, String district, boolean enabled) {
        return repo.saveAndFlush(RegionWelcomeConfig.builder()
            .regionCity(city).regionDistrict(district).enabled(enabled).build());
    }

    private void link(RegionWelcomeConfig cfg, String schoolId, String schoolName) {
        linkRepo.saveAndFlush(RegionWelcomeConfigSchool.builder()
            .configId(cfg.getId()).schoolId(schoolId).schoolName(schoolName).build());
    }

    @Test
    @DisplayName("同城市+区县可多存（区县通用 + 若干学校专属），学校ID全局唯一")
    void multipleConfigsPerDistrictAndGlobalSchoolUniqueness() {
        RegionWelcomeConfig generic = saveConfig("佛山市", "禅城区", true);
        RegionWelcomeConfig schoolA = saveConfig("佛山市", "禅城区", true);
        link(schoolA, "SCH-A", "A校");

        assertThat(repo.findAll()).hasSize(2);
        assertThat(linkRepo.existsBySchoolId("SCH-A")).isTrue();

        // 同一学校挂第二条配置 → 唯一键拒绝
        RegionWelcomeConfig schoolA2 = saveConfig("佛山市", "南海区", true);
        assertThrows(DataIntegrityViolationException.class,
            () -> linkRepo.saveAndFlush(RegionWelcomeConfigSchool.builder()
                .configId(schoolA2.getId()).schoolId("SCH-A").schoolName("A校").build()));
        assertThat(generic.getId()).isNotNull();
    }

    @Test
    @DisplayName("findDistrictGenericEnabled 仅返回启用的、无学校行的区县配置")
    void districtGenericQueryExcludesSchoolScopedAndDisabled() {
        RegionWelcomeConfig generic = saveConfig("佛山市", "禅城区", true);
        RegionWelcomeConfig schoolScoped = saveConfig("佛山市", "禅城区", true);
        link(schoolScoped, "SCH-A", "A校");
        saveConfig("佛山市", "禅城区", false); // 另一条停用通用行

        List<RegionWelcomeConfig> found = repo.findDistrictGenericEnabled("佛山市", "禅城区");
        assertThat(found).hasSize(1);
        assertThat(found.get(0).getId()).isEqualTo(generic.getId());
    }

    @Test
    @DisplayName("findEnabledBySchoolId 命中关联且启用的配置，停用则不返回")
    void enabledBySchoolIdLookup() {
        RegionWelcomeConfig school = saveConfig("佛山市", "禅城区", true);
        link(school, "SCH-A", "A校");

        assertThat(repo.findEnabledBySchoolId("SCH-A"))
            .singleElement()
            .extracting(RegionWelcomeConfig::getId)
            .isEqualTo(school.getId());

        school.setEnabled(false);
        repo.saveAndFlush(school);
        assertThat(repo.findEnabledBySchoolId("SCH-A")).isEmpty();
        assertThat(repo.findEnabledBySchoolId("SCH-Z")).isEmpty();
    }

    @Test
    @DisplayName("countDistrictGeneric 只数无学校行的配置，并可排除自身")
    void countDistrictGenericCountsOnlyGenericRows() {
        RegionWelcomeConfig generic = saveConfig("广州市", "天河区", true);
        RegionWelcomeConfig schoolScoped = saveConfig("广州市", "天河区", false);
        link(schoolScoped, "SCH-B", "B校");

        assertThat(repo.countDistrictGeneric("广州市", "天河区", null)).isEqualTo(1);
        assertThat(repo.countDistrictGeneric("广州市", "天河区", generic.getId())).isZero();
        assertThat(repo.countDistrictGeneric("广州市", "越秀区", null)).isZero();
    }

    @Test
    @DisplayName("视频字段可持久化并读回")
    void persistsVideoFields() {
        RegionWelcomeConfig cfg = RegionWelcomeConfig.builder()
            .regionCity("佛山市").regionDistrict("禅城区")
            .videoKey("welcome-videos/v.mp4")
            .videoUrl("http://x/v.mp4")
            .videoMediaId("VMEDIA")
            .videoMediaUploadedAt(java.time.LocalDateTime.of(2026, 12, 9, 10, 0))
            .enabled(true).build();
        RegionWelcomeConfig saved = repo.saveAndFlush(cfg);

        RegionWelcomeConfig reloaded = repo.findById(saved.getId()).orElseThrow();
        assertThat(reloaded.getVideoKey()).isEqualTo("welcome-videos/v.mp4");
        assertThat(reloaded.getVideoUrl()).isEqualTo("http://x/v.mp4");
        assertThat(reloaded.getVideoMediaId()).isEqualTo("VMEDIA");
        assertThat(reloaded.getVideoMediaUploadedAt())
            .isEqualTo(java.time.LocalDateTime.of(2026, 12, 9, 10, 0));
    }

    @Test
    @DisplayName("列表查询按城市、区县升序返回，启用过滤独立")
    void orderedAndEnabledList() {
        saveConfig("珠海市", "香洲区", true);
        saveConfig("东莞市", "南城区", true);
        saveConfig("中山市", "石岐区", false);

        List<RegionWelcomeConfig> ordered = repo.findAllByOrderByRegionCityAscRegionDistrictAsc();
        assertThat(ordered).extracting(RegionWelcomeConfig::getRegionCity)
            .containsExactly("东莞市", "中山市", "珠海市");

        assertThat(repo.findByEnabledTrue()).hasSize(2);
    }
}
