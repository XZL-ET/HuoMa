package com.bookstore.qrcode.service;

import com.bookstore.qrcode.dto.DocStatsFilter;
import com.bookstore.qrcode.entity.DocSubmission;
import com.bookstore.qrcode.repository.DocSubmissionRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 文书统计、明细分页、疑似重复排查与作废/恢复。
 *
 * <p>所有统计/明细查询只取 {@code voided = false} 的有效提交。日期闭区间在服务层
 * 换算为半开区间；{@code from > to} 时先交换。{@code preset=semester} 由
 * {@link #resolveFilter} 覆盖显式日期并替换为 {@link DocSemesterResolver} 的当前学期。</p>
 *
 * <p>作废清空去重键（允许重新签署），恢复时重建去重键；若同学生已有其他有效提交，
 * 恢复会被拒绝并抛出「该学生已有有效签署」。操作均记录审计日志
 * （{@code doc_submission.void/restore}）。</p>
 *
 * @author Bookstore Dev
 * @since 2026-12-04
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DocStatsService {

    static final String TARGET_TYPE = "doc_submission";
    private static final int MAX_VOID_REASON_LENGTH = 200;

    private final DocSubmissionRepository repository;
    private final ObjectMapper objectMapper;
    private final OperationLogService operationLogService;
    private final DocSemesterResolver semesterResolver;

    /** 汇总行：分组维度 + 有效份数 + 去重家长数。 */
    public record SummaryRow(String city, String district, String school, String grade,
                             String className, long count, long distinctCustomers) {
    }

    /** 明细行：原始提交 + 从 fieldData 解析出的学生/家长/电话。 */
    public record DetailRow(DocSubmission submission, String studentName, String parentName,
                            String phone) {
    }

    // ==================== 筛选解析 ====================

    /**
     * 规范化筛选条件：交换倒置的日期区间；当 {@code semesterPreset} 为真时忽略显式
     * from/to，改用当前学期区间。
     */
    public DocStatsFilter resolveFilter(DocStatsFilter filter, boolean semesterPreset, LocalDate today) {
        DocStatsFilter normalized = swapIfNeeded(filter);
        if (semesterPreset) {
            DocSemesterResolver.DateRange range = semesterResolver.currentSemester(today);
            return new DocStatsFilter(normalized.city(), normalized.district(), normalized.school(),
                normalized.grade(), normalized.className(), range.from(), range.to());
        }
        return normalized;
    }

    private static DocStatsFilter swapIfNeeded(DocStatsFilter filter) {
        if (filter == null) {
            return new DocStatsFilter(null, null, null, null, null, null, null);
        }
        LocalDate from = filter.from();
        LocalDate to = filter.to();
        if (from != null && to != null && from.isAfter(to)) {
            return new DocStatsFilter(filter.city(), filter.district(), filter.school(),
                filter.grade(), filter.className(), to, from);
        }
        return filter;
    }

    // ==================== 统计 / 明细 ====================

    /** 分组汇总（只含有效提交）。 */
    public List<SummaryRow> summary(DocStatsFilter filter) {
        DocStatsFilter f = swapIfNeeded(filter);
        List<Object[]> rows = repository.aggregate(f.city(), f.district(), f.school(), f.grade(),
            f.className(), startOfDay(f.from()), exclusiveEnd(f.to()));
        List<SummaryRow> result = new ArrayList<>(rows.size());
        for (Object[] row : rows) {
            result.add(new SummaryRow(
                (String) row[0], (String) row[1], (String) row[2], (String) row[3],
                (String) row[4], asLong(row[5]), asLong(row[6])));
        }
        return result;
    }

    /** 明细分页（只含有效提交）。 */
    public Page<DetailRow> details(DocStatsFilter filter, Pageable pageable) {
        DocStatsFilter f = swapIfNeeded(filter);
        return repository.search(f.city(), f.district(), f.school(), f.grade(), f.className(),
            startOfDay(f.from()), exclusiveEnd(f.to()), pageable).map(this::toDetailRow);
    }

    /** 全部明细（导出用，不分页）。 */
    public List<DetailRow> allDetails(DocStatsFilter filter) {
        DocStatsFilter f = swapIfNeeded(filter);
        return repository.searchAll(f.city(), f.district(), f.school(), f.grade(), f.className(),
                startOfDay(f.from()), exclusiveEnd(f.to()))
            .stream().map(this::toDetailRow).toList();
    }

    /** 已作废明细分页（恢复入口，筛选维度与明细一致）。 */
    public Page<DetailRow> voidedDetails(DocStatsFilter filter, Pageable pageable) {
        DocStatsFilter f = swapIfNeeded(filter);
        return repository.searchVoided(f.city(), f.district(), f.school(), f.grade(), f.className(),
            startOfDay(f.from()), exclusiveEnd(f.to()), pageable).map(this::toDetailRow);
    }

    // ==================== 疑似重复 ====================

    /**
     * 疑似重复分组：同校同年级同班同姓名多份、同客户同活码多份。
     *
     * @param days 最近天数；{@code null} 表示不限时间
     * @return 每组为一份重复提交集合；相同提交集合不会被重复列出
     */
    public List<List<DetailRow>> suspicious(Integer days) {
        LocalDateTime from = days == null ? null : LocalDateTime.now().minusDays(days);
        List<List<DetailRow>> groups = new ArrayList<>();
        Set<String> seen = new HashSet<>();

        for (Object[] row : repository.findDuplicateStudents(from)) {
            String school = (String) row[0];
            String grade = (String) row[1];
            String className = (String) row[2];
            String studentNameNorm = (String) row[3];
            addGroup(groups, seen, repository
                .findBySchoolNameAndGradeAndClassNameAndStudentNameNormAndVoidedFalse(
                    school, grade, className, studentNameNorm, from));
        }
        for (Object[] row : repository.findDuplicateCustomerQr(from)) {
            Long customerId = asLong(row[0]);
            Long qrCodeId = asLong(row[1]);
            addGroup(groups, seen,
                repository.findByCustomerIdAndQrCodeIdAndVoidedFalse(customerId, qrCodeId, from));
        }
        return groups;
    }

    private void addGroup(List<List<DetailRow>> groups, Set<String> seen, List<DocSubmission> submissions) {
        if (submissions == null || submissions.size() < 2) {
            return;
        }
        String key = submissions.stream()
            .map(DocSubmission::getId)
            .filter(id -> id != null)
            .sorted()
            .map(String::valueOf)
            .collect(Collectors.joining(","));
        if (key.isEmpty() || !seen.add(key)) {
            return;
        }
        groups.add(submissions.stream()
            .sorted(Comparator.comparing(DocSubmission::getSubmittedAt,
                Comparator.nullsLast(Comparator.<LocalDateTime>reverseOrder())))
            .map(this::toDetailRow)
            .collect(Collectors.toCollection(ArrayList::new)));
    }

    // ==================== 作废 / 恢复 ====================

    /** 作废一份提交：清空去重键，记录原因、操作人与时间。 */
    @Transactional
    public void voidSubmission(Long id, String reason, String operator) {
        String trimmedReason = reason == null ? null : reason.trim();
        if (trimmedReason == null || trimmedReason.isEmpty()) {
            throw new IllegalArgumentException("请填写作废原因");
        }
        if (trimmedReason.length() > MAX_VOID_REASON_LENGTH) {
            trimmedReason = trimmedReason.substring(0, MAX_VOID_REASON_LENGTH);
        }
        DocSubmission submission = repository.findById(id)
            .orElseThrow(() -> new IllegalArgumentException("提交不存在"));
        if (Boolean.TRUE.equals(submission.getVoided())) {
            throw new IllegalArgumentException("该提交已作废");
        }
        submission.setVoided(true);
        submission.setVoidReason(trimmedReason);
        submission.setVoidedBy(operator);
        submission.setVoidedAt(LocalDateTime.now());
        submission.setDedupKey(null);
        repository.save(submission);
        operationLogService.log(operator, "void", TARGET_TYPE, String.valueOf(id),
            "作废文书提交（原因：" + trimmedReason + "）");
    }

    /** 恢复一份已作废提交：重建去重键；若同学生已有有效提交则拒绝。 */
    @Transactional
    public void restoreSubmission(Long id, String operator) {
        DocSubmission submission = repository.findById(id)
            .orElseThrow(() -> new IllegalArgumentException("提交不存在"));
        if (!Boolean.TRUE.equals(submission.getVoided())) {
            throw new IllegalArgumentException("该提交未作废");
        }
        if (submission.getCustomerId() == null || submission.getQrCodeId() == null
            || submission.getStudentNameNorm() == null
            || submission.getStudentNameNorm().isBlank()) {
            throw new IllegalArgumentException("该提交缺少客户、活码或学生姓名，无法恢复");
        }
        String dedupKey = submission.getCustomerId() + ":" + submission.getQrCodeId() + ":"
            + submission.getStudentNameNorm();
        if (repository.findByDedupKey(dedupKey).isPresent()) {
            throw new IllegalArgumentException("该学生已有有效签署");
        }
        submission.setVoided(false);
        submission.setDedupKey(dedupKey);
        submission.setVoidReason(null);
        submission.setVoidedBy(null);
        submission.setVoidedAt(null);
        try {
            repository.saveAndFlush(submission);
        } catch (DataIntegrityViolationException e) {
            throw new IllegalArgumentException("该学生已有有效签署");
        }
        operationLogService.log(operator, "restore", TARGET_TYPE, String.valueOf(id),
            "恢复文书提交");
    }

    // ==================== 内部工具 ====================

    private DetailRow toDetailRow(DocSubmission submission) {
        String studentName = null;
        String parentName = null;
        String phone = null;
        try {
            JsonNode node = objectMapper.readTree(submission.getFieldData());
            if (node != null) {
                studentName = textOf(node, "studentName");
                parentName = textOf(node, "parentName");
                phone = textOf(node, "phone");
            }
        } catch (Exception e) {
            log.warn("解析文书 fieldData 失败: submission={}", submission.getId(), e);
        }
        return new DetailRow(submission, studentName, parentName, phone);
    }

    private static String textOf(JsonNode node, String key) {
        JsonNode value = node.get(key);
        if (value == null || value.isNull()) {
            return null;
        }
        String text = value.asText();
        return text == null || text.isBlank() ? null : text;
    }

    private static LocalDateTime startOfDay(LocalDate date) {
        return date == null ? null : date.atStartOfDay();
    }

    private static LocalDateTime exclusiveEnd(LocalDate date) {
        return date == null ? null : date.plusDays(1).atStartOfDay();
    }

    private static long asLong(Object value) {
        return value == null ? 0L : ((Number) value).longValue();
    }
}
