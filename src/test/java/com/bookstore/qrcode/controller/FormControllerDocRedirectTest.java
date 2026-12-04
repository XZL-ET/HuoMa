package com.bookstore.qrcode.controller;

import com.bookstore.qrcode.config.LoginSuccessHandler;
import com.bookstore.qrcode.config.SecurityConfig;
import com.bookstore.qrcode.entity.FormTemplate;
import com.bookstore.qrcode.entity.QrCode;
import com.bookstore.qrcode.repository.CustomerRepository;
import com.bookstore.qrcode.repository.EmployeeRepository;
import com.bookstore.qrcode.repository.FormSubmissionRepository;
import com.bookstore.qrcode.repository.FormTemplateRepository;
import com.bookstore.qrcode.repository.QrCodeGroupRepository;
import com.bookstore.qrcode.repository.QrCodeRepository;
import com.bookstore.qrcode.service.DocRoutingService;
import com.bookstore.qrcode.service.FormTemplateService;
import com.bookstore.qrcode.service.GradeTextbookCoverService;
import com.bookstore.qrcode.service.SchoolSelectionService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.web.servlet.MockMvc;

import java.util.Map;
import java.util.Optional;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrlPattern;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

/**
 * 旧收集表单链接在启用文书地区跳转到家长文书页，未启用时保持原表单。
 */
@WebMvcTest(FormController.class)
@Import(SecurityConfig.class)
@DisplayName("旧表单链接 — 文书跳转")
class FormControllerDocRedirectTest {

    @Autowired private MockMvc mockMvc;

    @MockBean private QrCodeRepository qrCodeRepo;
    @MockBean private FormTemplateRepository formTemplateRepo;
    @MockBean private FormSubmissionRepository submissionRepo;
    @MockBean private CustomerRepository customerRepo;
    @MockBean private QrCodeGroupRepository groupRepo;
    @MockBean private SchoolSelectionService schoolSelectionService;
    @MockBean private FormTemplateService formTemplateService;
    @MockBean private GradeTextbookCoverService gradeTextbookCoverService;
    @MockBean private DocRoutingService docRoutingService;
    @MockBean(name = "rateLimitRedisTemplate") private StringRedisTemplate rateLimitRedisTemplate;
    @MockBean private LoginSuccessHandler loginSuccessHandler;
    @MockBean private EmployeeRepository employeeRepo;

    private static QrCode qr() {
        return QrCode.builder().id(1L).schoolName("城关一小").schoolId("s1")
            .regionCity("兰州市").regionDistrict("城关区").build();
    }

    @Test
    @DisplayName("启用文书时旧表单链接 302 到文书页")
    void 启用文书时旧表单链接302到文书页() throws Exception {
        QrCode qr = qr();
        when(qrCodeRepo.findById(1L)).thenReturn(Optional.of(qr));
        when(docRoutingService.findCard(qr, 2L)).thenReturn(Optional.of(
            new DocRoutingService.DocCard("请签署意向确认单", "请点击阅读政策并完成签字", null,
                "https://huoma.gsxhsd.com/doc/1?c=2&sig=abc")));

        mockMvc.perform(get("/form/1").param("c", "2"))
            .andExpect(status().is3xxRedirection())
            .andExpect(redirectedUrlPattern("**/doc/1?c=2&sig=*"));
    }

    @Test
    @DisplayName("未启用文书保持原表单")
    void 未启用文书保持原表单() throws Exception {
        QrCode qr = qr();
        when(qrCodeRepo.findById(1L)).thenReturn(Optional.of(qr));
        when(docRoutingService.findCard(qr, 2L)).thenReturn(Optional.empty());
        when(formTemplateService.resolveTemplateId(qr)).thenReturn(1L);
        when(formTemplateRepo.findById(1L)).thenReturn(Optional.of(FormTemplate.builder()
            .id(1L).name("通用收集表单").fields("[]").tagMapping("{}").build()));
        when(formTemplateService.isImageMode()).thenReturn(false);
        when(formTemplateService.resolveImageCopy()).thenReturn(Map.of());
        when(schoolSelectionService.isCountyCode(qr)).thenReturn(false);

        mockMvc.perform(get("/form/1").param("c", "2"))
            .andExpect(status().isOk())
            .andExpect(view().name("form/fill"));
    }
}
