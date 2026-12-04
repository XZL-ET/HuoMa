package com.bookstore.qrcode.service;

import com.bookstore.qrcode.dto.DocStatsFilter;
import com.bookstore.qrcode.entity.DocSubmission;
import com.bookstore.qrcode.repository.DocSubmissionRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link DocStatsService} 单元测试：作废清空去重键、恢复冲突拒绝与学期预设覆盖。
 *
 * @author Bookstore Dev
 * @since 2026-12-04
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("DocStatsService 作废/恢复/学期预设")
class DocStatsServiceTest {

    private static final Long CUSTOMER_ID = 2L;
    private static final Long QR_ID = 3L;
    private static final String STUDENT = "张三";

    @Mock
    private DocSubmissionRepository repository;
    @Mock
    private OperationLogService operationLogService;
    @Mock
    private DocSemesterResolver semesterResolver;

    private DocStatsService service;

    @BeforeEach
    void setUp() {
        service = new DocStatsService(repository, new ObjectMapper(), operationLogService,
            semesterResolver);
    }

    private DocSubmission submission() {
        return DocSubmission.builder()
            .id(10L)
            .templateId(1L)
            .customerId(CUSTOMER_ID).qrCodeId(QR_ID)
            .studentNameNorm(STUDENT)
            .dedupKey("2:3:张三")
            .fieldData("{}").templateSnapshot("{}").regionVarsSnapshot("{}")
            .viewToken("token-a")
            .voided(false)
            .build();
    }

    @Test
    @DisplayName("作废清空去重键并记录日志")
    void 作废清空去重键并记录日志() {
        DocSubmission submission = submission();
        when(repository.findById(10L)).thenReturn(Optional.of(submission));
        when(repository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        service.voidSubmission(10L, "  重复签署  ", "admin");

        ArgumentCaptor<DocSubmission> captor = ArgumentCaptor.forClass(DocSubmission.class);
        verify(repository).save(captor.capture());
        DocSubmission saved = captor.getValue();
        assertThat(saved.getVoided()).isTrue();
        assertThat(saved.getDedupKey()).isNull();
        assertThat(saved.getVoidReason()).isEqualTo("重复签署");
        assertThat(saved.getVoidedBy()).isEqualTo("admin");
        assertThat(saved.getVoidedAt()).isNotNull();

        verify(operationLogService).log("admin", "void", "doc_submission", "10",
            "作废文书提交（原因：重复签署）");
    }

    @Test
    @DisplayName("作废原因为空被拒绝")
    void 作废原因为空被拒绝() {
        assertThatThrownBy(() -> service.voidSubmission(10L, "   ", "admin"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("请填写作废原因");
        verify(repository, never()).save(any());
    }

    @Test
    @DisplayName("恢复时同学生已有有效单则拒绝")
    void 恢复时同学生已有有效单则拒绝() {
        DocSubmission voided = submission();
        voided.setVoided(true);
        voided.setDedupKey(null);
        when(repository.findById(10L)).thenReturn(Optional.of(voided));

        DocSubmission existing = submission();
        existing.setId(11L);
        when(repository.findByDedupKey("2:3:张三")).thenReturn(Optional.of(existing));

        assertThatThrownBy(() -> service.restoreSubmission(10L, "admin"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("已有有效签署");
        verify(repository, never()).saveAndFlush(any());
    }

    @Test
    @DisplayName("恢复重建去重键并记录日志")
    void 恢复重建去重键并记录日志() {
        DocSubmission voided = submission();
        voided.setVoided(true);
        voided.setDedupKey(null);
        voided.setVoidReason("重复");
        voided.setVoidedBy("admin");
        when(repository.findById(10L)).thenReturn(Optional.of(voided));
        when(repository.findByDedupKey("2:3:张三")).thenReturn(Optional.empty());
        when(repository.saveAndFlush(any())).thenAnswer(inv -> inv.getArgument(0));

        service.restoreSubmission(10L, "admin");

        ArgumentCaptor<DocSubmission> captor = ArgumentCaptor.forClass(DocSubmission.class);
        verify(repository).saveAndFlush(captor.capture());
        DocSubmission saved = captor.getValue();
        assertThat(saved.getVoided()).isFalse();
        assertThat(saved.getDedupKey()).isEqualTo("2:3:张三");
        assertThat(saved.getVoidReason()).isNull();

        verify(operationLogService).log("admin", "restore", "doc_submission", "10", "恢复文书提交");
    }

    @Test
    @DisplayName("恢复时缺少活码被拒绝，不拼接 null 去重键")
    void 恢复时缺少活码被拒绝() {
        DocSubmission voided = submission();
        voided.setVoided(true);
        voided.setDedupKey(null);
        voided.setQrCodeId(null);
        when(repository.findById(10L)).thenReturn(Optional.of(voided));

        assertThatThrownBy(() -> service.restoreSubmission(10L, "admin"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("缺少");
        verify(repository, never()).findByDedupKey(anyString());
        verify(repository, never()).saveAndFlush(any());
    }

    @Test
    @DisplayName("疑似重复组内明细沿用分组时间窗")
    void 疑似重复组内明细沿用分组时间窗() {
        DocSubmission a = submission();
        a.setId(1L);
        DocSubmission b = submission();
        b.setId(2L);
        when(repository.findDuplicateStudents(any()))
            .thenReturn(List.<Object[]>of(new Object[]{"城关一中", "七年级", "一班", "张三"}));
        when(repository.findDuplicateCustomerQr(any())).thenReturn(List.of());
        when(repository.findBySchoolNameAndGradeAndClassNameAndStudentNameNormAndVoidedFalse(
            eq("城关一中"), eq("七年级"), eq("一班"), eq("张三"), any()))
            .thenReturn(List.of(a, b));

        service.suspicious(30);

        ArgumentCaptor<LocalDateTime> fromCaptor = ArgumentCaptor.forClass(LocalDateTime.class);
        verify(repository).findDuplicateStudents(fromCaptor.capture());
        LocalDateTime window = fromCaptor.getValue();
        assertThat(window).isNotNull();
        verify(repository).findBySchoolNameAndGradeAndClassNameAndStudentNameNormAndVoidedFalse(
            eq("城关一中"), eq("七年级"), eq("一班"), eq("张三"), eq(window));
    }

    @Test
    @DisplayName("学期预设覆盖显式日期")
    void 学期预设覆盖显式日期() {
        LocalDate today = LocalDate.of(2026, 3, 1);
        when(semesterResolver.currentSemester(today)).thenReturn(
            new DocSemesterResolver.DateRange(LocalDate.of(2026, 2, 20), LocalDate.of(2026, 7, 10)));

        DocStatsFilter explicit = new DocStatsFilter("兰州市", null, null, null, null,
            LocalDate.of(2020, 1, 1), LocalDate.of(2020, 2, 1));

        DocStatsFilter resolved = service.resolveFilter(explicit, true, today);

        assertThat(resolved.city()).isEqualTo("兰州市");
        assertThat(resolved.from()).isEqualTo(LocalDate.of(2026, 2, 20));
        assertThat(resolved.to()).isEqualTo(LocalDate.of(2026, 7, 10));
    }

    @Test
    @DisplayName("日期倒置时交换区间")
    void 日期倒置时交换区间() {
        DocStatsFilter inverted = new DocStatsFilter(null, null, null, null, null,
            LocalDate.of(2026, 5, 1), LocalDate.of(2026, 3, 1));

        DocStatsFilter resolved = service.resolveFilter(inverted, false, LocalDate.of(2026, 3, 1));

        assertThat(resolved.from()).isEqualTo(LocalDate.of(2026, 3, 1));
        assertThat(resolved.to()).isEqualTo(LocalDate.of(2026, 5, 1));
    }
}
