package com.bookstore.qrcode.controller;

import com.bookstore.qrcode.config.LoginSuccessHandler;
import com.bookstore.qrcode.config.SecurityConfig;
import com.bookstore.qrcode.repository.DocSubmissionRepository;
import com.bookstore.qrcode.repository.EmployeeRepository;
import com.bookstore.qrcode.repository.QrCodeRepository;
import com.bookstore.qrcode.service.DocExportService;
import com.bookstore.qrcode.service.DocStatsService;
import com.bookstore.qrcode.service.DocTemplateService;
import com.bookstore.qrcode.service.TagService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 文书表单后台权限与匿名访问测试。
 *
 * <p>验证三个后台区块（模板、地区、统计）仅管理员可访问，而家长端 {@code /doc/**}
 * 仍对匿名访客开放；回归 Task 14 恰在 {@code SecurityConfig} 增加 ROLE_ADMIN 规则。</p>
 */
@WebMvcTest(controllers = {AdminDocTemplateController.class, AdminDocStatsController.class})
@Import(SecurityConfig.class)
@DisplayName("文书表单 — 权限与匿名访问")
class DocSecurityWebTest {

    @Autowired private MockMvc mockMvc;

    // 模板后台依赖
    @MockBean private DocTemplateService templateService;
    @MockBean private TagService tagService;
    // 统计后台依赖
    @MockBean private DocStatsService statsService;
    @MockBean private DocExportService exportService;
    @MockBean private DocSubmissionRepository submissionRepo;
    @MockBean private QrCodeRepository qrCodeRepo;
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
    @DisplayName("匿名访客仍可打开家长文书填写页（非 401/403）")
    void 匿名访客仍可打开家长文书页() throws Exception {
        // 该切片未装配 DocController，故 /doc/1 无处理器返回 404；关键是被安全链放行而非拦截
        mockMvc.perform(get("/doc/1"))
            .andExpect(result -> assertThat(result.getResponse().getStatus())
                .isNotIn(401, 403));
    }
}
