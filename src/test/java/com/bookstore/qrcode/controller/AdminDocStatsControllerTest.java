package com.bookstore.qrcode.controller;

import com.bookstore.qrcode.config.LoginSuccessHandler;
import com.bookstore.qrcode.config.SecurityConfig;
import com.bookstore.qrcode.dto.DocStatsFilter;
import com.bookstore.qrcode.entity.DocSubmission;
import com.bookstore.qrcode.repository.DocSubmissionRepository;
import com.bookstore.qrcode.repository.EmployeeRepository;
import com.bookstore.qrcode.repository.QrCodeRepository;
import com.bookstore.qrcode.service.DocExportService;
import com.bookstore.qrcode.service.DocStatsService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MockMvc;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.startsWith;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 文书统计页 Web 层测试：导出链接、作废/恢复的 CSRF 语义与已作废视图。
 */
@WebMvcTest(AdminDocStatsController.class)
@Import(SecurityConfig.class)
@WithMockUser(username = "admin", roles = "ADMIN")
@DisplayName("文书统计页 — Web 层")
class AdminDocStatsControllerTest {

    @Autowired private MockMvc mockMvc;

    @MockBean private DocStatsService statsService;
    @MockBean private DocExportService exportService;
    @MockBean private DocSubmissionRepository submissionRepo;
    @MockBean private QrCodeRepository qrCodeRepo;
    @MockBean private EmployeeRepository employeeRepo;
    @MockBean private LoginSuccessHandler loginSuccessHandler;
    @MockBean(name = "rateLimitRedisTemplate") private StringRedisTemplate rateLimitRedisTemplate;

    private static DocSubmission submission(long id, boolean voided) {
        return DocSubmission.builder()
            .id(id)
            .templateId(1L)
            .regionCity("兰州市").regionDistrict("城关区")
            .customerId(2L).qrCodeId(3L)
            .schoolName("城关一中").grade("七年级").className("一班")
            .studentNameNorm("张三")
            .fieldData("{\"studentName\":\"张三\",\"parentName\":\"张父\",\"phone\":\"13800000000\"}")
            .templateSnapshot("{}").regionVarsSnapshot("{}")
            .viewToken("token-" + id)
            .voided(voided)
            .voidReason(voided ? "重复签署" : null)
            .voidedAt(voided ? LocalDateTime.of(2026, 3, 2, 9, 0) : null)
            .submittedAt(LocalDateTime.of(2026, 3, 1, 10, 0))
            .build();
    }

    private void stubResolveFilter() {
        when(statsService.resolveFilter(any(), anyBoolean(), any()))
            .thenAnswer(invocation -> invocation.getArgument(0));
    }

    private void stubEmptyDefaultView() {
        stubResolveFilter();
        when(statsService.summary(any())).thenReturn(List.of());
        when(statsService.details(any(), any(Pageable.class))).thenReturn(Page.empty());
    }

    @Test
    @DisplayName("GET 渲染导出链接为预留的 .xlsx/.zip 端点，且不带 view")
    void rendersExportLinks() throws Exception {
        stubEmptyDefaultView();

        mockMvc.perform(get("/admin/doc-stats").param("city", "兰州市"))
            .andExpect(status().isOk())
            .andExpect(content().string(containsString("/admin/doc-stats/export.xlsx")))
            .andExpect(content().string(containsString("/admin/doc-stats/export.zip")))
            .andExpect(content().string(not(containsString("/export/excel"))))
            .andExpect(content().string(not(containsString("/export/zip"))))
            .andExpect(content().string(containsString("city=%E5%85%B0%E5%B7%9E%E5%B8%82")));
    }

    @Test
    @DisplayName("疑似重复视图导出链接不携带 view=suspicious")
    void suspiciousExportOmitsView() throws Exception {
        stubResolveFilter();
        when(statsService.suspicious(any())).thenReturn(List.of());

        mockMvc.perform(get("/admin/doc-stats").param("view", "suspicious"))
            .andExpect(status().isOk())
            .andExpect(content().string(containsString("href=\"/admin/doc-stats/export.xlsx\"")))
            .andExpect(content().string(containsString("href=\"/admin/doc-stats/export.zip\"")))
            .andExpect(content().string(not(containsString("export.xlsx?view="))))
            .andExpect(content().string(not(containsString("export.zip?view="))));
    }

    @Test
    @DisplayName("GET export.xlsx 返回附件下载与正确类型")
    void exportExcelReturnsAttachment() throws Exception {
        stubResolveFilter();
        when(statsService.summary(any())).thenReturn(List.of());
        when(statsService.allDetails(any())).thenReturn(List.of());

        mockMvc.perform(get("/admin/doc-stats/export.xlsx").param("city", "兰州市"))
            .andExpect(status().isOk())
            .andExpect(content().contentType(
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
            .andExpect(header().string("Content-Disposition",
                startsWith("attachment; filename=\"doc-stats-")));
    }

    @Test
    @DisplayName("GET export.zip 返回附件下载与正确类型")
    void exportZipReturnsAttachment() throws Exception {
        stubResolveFilter();
        when(statsService.allDetails(any())).thenReturn(List.of());

        mockMvc.perform(get("/admin/doc-stats/export.zip"))
            .andExpect(status().isOk())
            .andExpect(content().contentType("application/zip"))
            .andExpect(header().string("Content-Disposition",
                startsWith("attachment; filename=\"doc-submissions-")));
    }

    @Test
    @DisplayName("导出端点把当前筛选与学期预设转发给 resolveFilter")
    void exportEndpointsForwardFilter() throws Exception {
        stubResolveFilter();
        when(statsService.summary(any())).thenReturn(List.of());
        when(statsService.allDetails(any())).thenReturn(List.of());

        mockMvc.perform(get("/admin/doc-stats/export.xlsx")
                .param("city", "兰州市")
                .param("district", "城关区")
                .param("from", "2026-01-02")
                .param("preset", "semester"))
            .andExpect(status().isOk())
            .andExpect(content().contentType(
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
            .andExpect(header().string("Content-Disposition",
                startsWith("attachment; filename=\"doc-stats-")));

        ArgumentCaptor<DocStatsFilter> xlsxFilter = ArgumentCaptor.forClass(DocStatsFilter.class);
        verify(statsService).resolveFilter(xlsxFilter.capture(), eq(true), any());
        assertThat(xlsxFilter.getValue().city()).isEqualTo("兰州市");
        assertThat(xlsxFilter.getValue().district()).isEqualTo("城关区");
        assertThat(xlsxFilter.getValue().from()).isEqualTo(LocalDate.of(2026, 1, 2));

        clearInvocations(statsService);

        mockMvc.perform(get("/admin/doc-stats/export.zip")
                .param("city", "兰州市")
                .param("from", "2026-01-02")
                .param("preset", "semester"))
            .andExpect(status().isOk())
            .andExpect(content().contentType("application/zip"))
            .andExpect(header().string("Content-Disposition",
                startsWith("attachment; filename=\"doc-submissions-")));

        ArgumentCaptor<DocStatsFilter> zipFilter = ArgumentCaptor.forClass(DocStatsFilter.class);
        verify(statsService).resolveFilter(zipFilter.capture(), eq(true), any());
        assertThat(zipFilter.getValue().city()).isEqualTo("兰州市");
        assertThat(zipFilter.getValue().from()).isEqualTo(LocalDate.of(2026, 1, 2));
    }

    @Test
    @DisplayName("POST 作废带 CSRF 重定向成功")
    void voidWithCsrfRedirects() throws Exception {
        mockMvc.perform(post("/admin/doc-stats/10/void").param("reason", "重复签署").with(csrf()))
            .andExpect(status().is3xxRedirection());

        verify(statsService).voidSubmission(eq(10L), eq("重复签署"), any());
    }

    @Test
    @DisplayName("POST 作废缺 CSRF 被拒绝（403）")
    void voidWithoutCsrfForbidden() throws Exception {
        mockMvc.perform(post("/admin/doc-stats/10/void").param("reason", "重复签署"))
            .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("POST 恢复带 CSRF 重定向成功")
    void restoreWithCsrfRedirects() throws Exception {
        mockMvc.perform(post("/admin/doc-stats/10/restore").with(csrf()))
            .andExpect(status().is3xxRedirection());

        verify(statsService).restoreSubmission(eq(10L), any());
    }

    @Test
    @DisplayName("view=voided 列出作废行并提供恢复入口")
    void voidedViewListsRowsWithRestore() throws Exception {
        stubResolveFilter();
        DocSubmission voided = submission(10L, true);
        DocStatsService.DetailRow row = new DocStatsService.DetailRow(voided, "张三", "张父", "13800000000");
        when(statsService.voidedDetails(any(), any(Pageable.class)))
            .thenReturn(new PageImpl<>(List.of(row)));

        mockMvc.perform(get("/admin/doc-stats").param("view", "voided"))
            .andExpect(status().isOk())
            .andExpect(content().string(containsString("已作废提交")))
            .andExpect(content().string(containsString("重复签署")))
            .andExpect(content().string(containsString("张三")))
            .andExpect(content().string(containsString("恢复")))
            .andExpect(content().string(containsString("/admin/doc-stats/10/restore")));
    }
}
