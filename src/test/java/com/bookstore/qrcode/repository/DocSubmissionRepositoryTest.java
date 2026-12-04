package com.bookstore.qrcode.repository;

import com.bookstore.qrcode.entity.DocSubmission;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.jdbc.Sql;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * DocSubmissionRepository 数据访问测试。
 *
 * <p>覆盖可空去重键的唯一约束语义与按查看令牌查找。</p>
 *
 * @author Bookstore Dev
 * @since 2026-12-03
 */
@DataJpaTest
@ActiveProfiles("test")
@Sql(scripts = "classpath:schema-test.sql")
@DisplayName("DocSubmissionRepository 去重与令牌查询")
class DocSubmissionRepositoryTest {

    @Autowired
    private DocSubmissionRepository repo;

    private DocSubmission sub(String dedupKey, String token) {
        return DocSubmission.builder()
            .templateId(1L).customerId(2L).qrCodeId(3L)
            .studentNameNorm("张三").dedupKey(dedupKey).viewToken(token)
            .fieldData("{}").templateSnapshot("{}").regionVarsSnapshot("{}").build();
    }

    @Test
    @DisplayName("允许重复的 NULL 去重键")
    void 允许重复的NULL去重键() {
        repo.saveAndFlush(sub(null, "token-a"));
        repo.saveAndFlush(sub(null, "token-b"));
        assertThat(repo.count()).isEqualTo(2);
    }

    @Test
    @DisplayName("非空去重键冲突抛异常")
    void 非空去重键冲突抛异常() {
        repo.saveAndFlush(sub("2:3:张三", "token-a"));
        assertThatThrownBy(() -> repo.saveAndFlush(sub("2:3:张三", "token-b")))
            .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    @DisplayName("按查看令牌查找")
    void 按查看令牌查找() {
        repo.saveAndFlush(sub("2:3:张三", "token-a"));
        assertThat(repo.findByViewToken("token-a")).isPresent();
    }
}
