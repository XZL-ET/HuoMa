package com.bookstore.qrcode.repository;

import com.bookstore.qrcode.entity.DocSubmission;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.jdbc.Sql;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * DocSubmissionRepository 统计/汇总/疑似重复查询测试。
 *
 * <p>覆盖：有效份数与去重家长数聚合、作废单排除、同班同姓名重复、同客户同活码重复。</p>
 *
 * @author Bookstore Dev
 * @since 2026-12-04
 */
@DataJpaTest
@ActiveProfiles("test")
@Sql(scripts = "classpath:schema-test.sql")
@DisplayName("DocSubmissionRepository 文书统计与疑似重复")
class DocStatsRepositoryTest {

    private static final String CITY = "兰州市";
    private static final String DISTRICT = "城关区";
    private static final String SCHOOL = "城关一中";
    private static final String GRADE = "七年级";
    private static final String CLASS = "一班";
    private static final LocalDateTime AT = LocalDateTime.of(2026, 3, 1, 10, 0);

    @Autowired
    private DocSubmissionRepository repo;

    private int tokenSeq = 0;

    private DocSubmission sub(Long customerId, Long qrId, String studentNameNorm,
                              boolean voided, LocalDateTime submittedAt) {
        return DocSubmission.builder()
            .templateId(1L)
            .regionCity(CITY).regionDistrict(DISTRICT)
            .customerId(customerId).qrCodeId(qrId)
            .schoolName(SCHOOL).grade(GRADE).className(CLASS)
            .studentNameNorm(studentNameNorm)
            .dedupKey(null)
            .fieldData("{\"studentName\":\"" + studentNameNorm + "\"}")
            .templateSnapshot("{}").regionVarsSnapshot("{}")
            .viewToken("token-" + (++tokenSeq))
            .voided(voided)
            .submittedAt(submittedAt)
            .build();
    }

    @Test
    @DisplayName("汇总有效份数与去重家长数")
    void 汇总有效份数与去重家长数() {
        repo.saveAndFlush(sub(1L, 10L, "张三", false, AT));
        repo.saveAndFlush(sub(1L, 10L, "李四", false, AT));
        repo.saveAndFlush(sub(2L, 10L, "王五", false, AT));

        List<Object[]> rows = repo.aggregate(null, null, null, null, null, null, null);

        assertThat(rows).hasSize(1);
        Object[] row = rows.get(0);
        assertThat(row[2]).isEqualTo(SCHOOL);
        assertThat(((Number) row[5]).longValue()).isEqualTo(3L);
        assertThat(((Number) row[6]).longValue()).isEqualTo(2L);
    }

    @Test
    @DisplayName("作废单不计入汇总")
    void 作废单不计入汇总() {
        repo.saveAndFlush(sub(1L, 10L, "张三", false, AT));
        repo.saveAndFlush(sub(2L, 10L, "李四", false, AT));
        repo.saveAndFlush(sub(3L, 10L, "王五", true, AT));

        List<Object[]> rows = repo.aggregate(null, null, null, null, null, null, null);

        assertThat(rows).hasSize(1);
        assertThat(((Number) rows.get(0)[5]).longValue()).isEqualTo(2L);
    }

    @Test
    @DisplayName("同班同姓名多份进入疑似重复")
    void 同班同姓名多份进入疑似重复() {
        repo.saveAndFlush(sub(1L, 10L, "张三", false, AT));
        repo.saveAndFlush(sub(2L, 11L, "张三", false, AT));

        List<Object[]> rows = repo.findDuplicateStudents(null);

        assertThat(rows).hasSize(1);
        Object[] row = rows.get(0);
        assertThat(row[0]).isEqualTo(SCHOOL);
        assertThat(row[1]).isEqualTo(GRADE);
        assertThat(row[2]).isEqualTo(CLASS);
        assertThat(row[3]).isEqualTo("张三");
        assertThat(((Number) row[4]).longValue()).isEqualTo(2L);
    }

    @Test
    @DisplayName("同客户同活码多份进入疑似重复")
    void 同客户同活码多份进入疑似重复() {
        repo.saveAndFlush(sub(5L, 9L, "张三", false, AT));
        repo.saveAndFlush(sub(5L, 9L, "李四", false, AT));

        List<Object[]> rows = repo.findDuplicateCustomerQr(null);

        assertThat(rows).hasSize(1);
        Object[] row = rows.get(0);
        assertThat(((Number) row[0]).longValue()).isEqualTo(5L);
        assertThat(((Number) row[1]).longValue()).isEqualTo(9L);
        assertThat(((Number) row[2]).longValue()).isEqualTo(2L);
    }

    @Test
    @DisplayName("已作废分页只返回作废行，按作废时间倒序且支持筛选")
    void 已作废分页只返回作废行并支持筛选() {
        repo.saveAndFlush(sub(1L, 10L, "张三", false, AT));

        DocSubmission firstVoided = sub(2L, 10L, "李四", true, AT);
        firstVoided.setVoidReason("重复签署");
        firstVoided.setVoidedAt(AT.plusHours(1));
        firstVoided = repo.saveAndFlush(firstVoided);

        DocSubmission secondVoided = sub(3L, 10L, "王五", true, AT);
        secondVoided.setVoidReason("信息有误");
        secondVoided.setVoidedAt(AT.plusHours(2));
        secondVoided = repo.saveAndFlush(secondVoided);

        Page<DocSubmission> page = repo.searchVoided(null, null, null, null, null, null, null,
            PageRequest.of(0, 30));

        assertThat(page.getTotalElements()).isEqualTo(2L);
        assertThat(page.getContent()).extracting(DocSubmission::getId)
            .containsExactly(secondVoided.getId(), firstVoided.getId());

        Page<DocSubmission> filtered = repo.searchVoided(null, "七里河区", null, null, null,
            null, null, PageRequest.of(0, 30));
        assertThat(filtered.getContent()).isEmpty();
    }
}
