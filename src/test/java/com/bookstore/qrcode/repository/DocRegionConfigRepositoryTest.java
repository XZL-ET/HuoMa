package com.bookstore.qrcode.repository;

import com.bookstore.qrcode.entity.DocRegionConfig;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.jdbc.Sql;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * DocRegionConfigRepository 数据访问测试：欢迎语字段持久化。
 *
 * @author Bookstore Dev
 * @since 2026-12-09
 */
@DataJpaTest
@ActiveProfiles("test")
@Sql(scripts = "classpath:schema-test.sql")
@DisplayName("DocRegionConfigRepository 欢迎语持久化")
class DocRegionConfigRepositoryTest {

    @Autowired
    private DocRegionConfigRepository repo;

    @Test
    @DisplayName("保存并读回欢迎语")
    void 保存并读回欢迎语() {
        DocRegionConfig saved = repo.saveAndFlush(DocRegionConfig.builder()
            .regionCity("兰州市").regionDistrict("城关区").templateId(1L).enabled(true)
            .welcomeText("家长您好，请签署确认单").build());

        assertThat(repo.findById(saved.getId()).orElseThrow().getWelcomeText())
            .isEqualTo("家长您好，请签署确认单");
    }

    @Test
    @DisplayName("欢迎语可空")
    void 欢迎语可空() {
        DocRegionConfig saved = repo.saveAndFlush(DocRegionConfig.builder()
            .regionCity("兰州市").regionDistrict("七里河区").templateId(1L).enabled(true).build());

        assertThat(repo.findById(saved.getId()).orElseThrow().getWelcomeText()).isNull();
    }
}
