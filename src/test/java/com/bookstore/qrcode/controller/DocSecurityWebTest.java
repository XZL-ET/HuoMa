package com.bookstore.qrcode.controller;

import com.bookstore.qrcode.config.LoginSuccessHandler;
import com.bookstore.qrcode.config.SecurityConfig;
import com.bookstore.qrcode.dto.DocStatsFilter;
import com.bookstore.qrcode.repository.DocSubmissionRepository;
import com.bookstore.qrcode.repository.EmployeeRepository;
import com.bookstore.qrcode.repository.QrCodeRepository;
import com.bookstore.qrcode.repository.SchoolRepository;
import com.bookstore.qrcode.service.DocExportService;
import com.bookstore.qrcode.service.DocRegionConfigService;
import com.bookstore.qrcode.service.DocStatsService;
import com.bookstore.qrcode.service.DocTemplateService;
import com.bookstore.qrcode.service.FileStorageService;
import com.bookstore.qrcode.service.OperationLogService;
import com.bookstore.qrcode.service.SchoolSelectionService;
import com.bookstore.qrcode.service.SchoolSupervisionPhoneService;
import com.bookstore.qrcode.service.TagService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.Page;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 文书表单后台权限与匿名访问测试。
 *
 * <p>用例覆盖：模板后台（非管理员 403 / 管理员 200）、统计后台（非管理员 403 /
 * 管理员 200）、地区后台（非管理员 403），以及家长端 {@code /doc/**} 对匿名访客
 * 放行（请求越过安全链到达 DispatcherServlet，因本切片未装配 {@code DocController}
 * 而返回 404）。回归 Task 14 在 {@code SecurityConfig} 增加 ROLE_ADMIN 规则。</p>
 */
@WebMvcTest(controllers = {
    AdminDocTemplateController.class,
    AdminDocStatsController.class,
    AdminDocRegionController.class
})
@Import(SecurityConfig.class)
@DisplayName("文书表单 — 权限与匿名访问")
class DocSecurityWebTest {

    @Autowired private MockMvc mockMvc;

    // 模板后台依赖
    @MockBean private DocTemplateService templateService;
    @MockBean private TagService tagService;
    @MockBean private FileStorageService fileStorageService;
    // 统计后台依赖
    @MockBean private DocStatsService statsService;
    @MockBean private DocExportService exportService;
    @MockBean private DocSubmissionRepository submissionRepo;
    @MockBean private QrCodeRepository qrCodeRepo;
    // 地区后台依赖
    @MockBean private DocRegionConfigService regionService;
    @MockBean private SchoolSupervisionPhoneService phoneService;
    @MockBean private SchoolSelectionService schoolSelectionService;
    @MockBean private SchoolRepository schoolRepo;
    @MockBean private OperationLogService operationLogService;
    // 安全配置依赖
    @MockBean private LoginSuccessHandler loginSuccessHandler;
    @MockBean(name = "rateLimitRedisTemplate") private StringRedisTemplate rateLimitRedisTemplate;
    @MockBean private EmployeeRepository employeeRepo;

    @Test
    @DisplayName("非管理员访问后台文书模板被拒（403）")
    void 非管理员访问后台文书模板被拒() throws Exception {
        // 修复前规则缺失，普通用户可直接渲染列表（200）；修复后应被安全链拦截为 403
        when(templateService.listAll()).thenReturn(List.of());

        mockMvc.perform(get("/admin/doc-templates").with(user("u").roles("USER")))
            .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("管理员可访问后台文书模板（200）")
    void 管理员可访问后台文书模板() throws Exception {
        when(templateService.listAll()).thenReturn(List.of());

        mockMvc.perform(get("/admin/doc-templates").with(user("admin").roles("ADMIN")))
            .andExpect(status().isOk());
    }

    @Test
    @DisplayName("非管理员访问后台文书统计被拒（403）")
    void 非管理员访问后台文书统计被拒() throws Exception {
        mockMvc.perform(get("/admin/doc-stats").with(user("u").roles("USER")))
            .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("管理员可访问后台文书统计（200）")
    void 管理员可访问后台文书统计() throws Exception {
        when(statsService.resolveFilter(any(), anyBoolean(), any()))
            .thenAnswer(invocation -> invocation.getArgument(0));
        when(statsService.summary(any())).thenReturn(List.of());
        when(statsService.details(any(), any())).thenReturn(Page.empty());

        mockMvc.perform(get("/admin/doc-stats").with(user("admin").roles("ADMIN")))
            .andExpect(status().isOk());
    }

    @Test
    @DisplayName("非管理员访问后台文书地区配置被拒（403）")
    void 非管理员访问后台文书地区配置被拒() throws Exception {
        mockMvc.perform(get("/admin/doc-regions").with(user("u").roles("USER")))
            .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("匿名访客访问 /doc/** 越过安全链（404，而非 302 跳登录）")
    void 匿名访客访问家长文书页越过安全链() throws Exception {
        // 该切片未装配 DocController，若安全链放行则请求到达 DispatcherServlet 并返回 404；
        // 若 permitAll 规则缺失，匿名请求会被 formLogin 重定向为 302 → /login，故 404 即证明放行。
        mockMvc.perform(get("/doc/1"))
            .andExpect(status().isNotFound());
    }
}
