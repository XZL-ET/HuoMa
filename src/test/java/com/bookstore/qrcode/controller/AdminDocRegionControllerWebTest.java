package com.bookstore.qrcode.controller;

import com.bookstore.qrcode.config.LoginSuccessHandler;
import com.bookstore.qrcode.config.SecurityConfig;
import com.bookstore.qrcode.dto.DocSchema;
import com.bookstore.qrcode.entity.DocRegionConfig;
import com.bookstore.qrcode.entity.DocTemplate;
import com.bookstore.qrcode.entity.School;
import com.bookstore.qrcode.repository.EmployeeRepository;
import com.bookstore.qrcode.repository.QrCodeRepository;
import com.bookstore.qrcode.repository.SchoolRepository;
import com.bookstore.qrcode.service.DocRegionConfigService;
import com.bookstore.qrcode.service.DocTemplateService;
import com.bookstore.qrcode.service.OperationLogService;
import com.bookstore.qrcode.service.SchoolSelectionService;
import com.bookstore.qrcode.service.SchoolSupervisionPhoneService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 地区文书配置页渲染冒烟测试：验证 Thymeleaf 模板可解析、变量与电话区块正常渲染。
 */
@WebMvcTest(AdminDocRegionController.class)
@Import(SecurityConfig.class)
@WithMockUser(username = "admin", roles = "ADMIN")
@DisplayName("地区文书配置页 — 渲染冒烟")
class AdminDocRegionControllerWebTest {

    @Autowired private MockMvc mockMvc;

    @MockBean private DocRegionConfigService regionService;
    @MockBean private DocTemplateService templateService;
    @MockBean private SchoolSupervisionPhoneService phoneService;
    @MockBean private SchoolSelectionService schoolSelectionService;
    @MockBean private QrCodeRepository qrCodeRepo;
    @MockBean private SchoolRepository schoolRepo;
    @MockBean private OperationLogService operationLogService;
    @MockBean private LoginSuccessHandler loginSuccessHandler;
    @MockBean(name = "rateLimitRedisTemplate") private StringRedisTemplate rateLimitRedisTemplate;
    @MockBean private EmployeeRepository employeeRepo;

    @Test
    @DisplayName("空数据列表渲染 200")
    void 空列表渲染() throws Exception {
        when(templateService.listAll()).thenReturn(List.of());
        when(regionService.listAll()).thenReturn(List.of());
        when(qrCodeRepo.findDistinctCityDistrictPairs()).thenReturn(List.of());

        mockMvc.perform(get("/admin/doc-regions"))
            .andExpect(status().isOk())
            .andExpect(content().string(org.hamcrest.Matchers.containsString("地区文书配置")))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("暂无地区配置")));
    }

    @Test
    @DisplayName("配置行渲染变量、未使用变量与目录上传")
    void 配置行渲染() throws Exception {
        DocTemplate template = DocTemplate.builder().id(1L).name("意向确认单").title("标题")
            .schemaJson("{\"sections\":[]}").build();
        DocRegionConfig config = DocRegionConfig.builder().id(1L)
            .regionCity("兰州市").regionDistrict("城关区").templateId(1L).enabled(true)
            .variables("{\"policy_text\":\"政策A\",\"directory_pdf\":{\"url\":\"https://oss/c.pdf\",\"key\":\"k\"},\"legacy\":\"旧值\"}")
            .build();
        List<DocSchema.Variable> vars = List.of(
            new DocSchema.Variable("policy_text", "政策正文", DocSchema.KIND_TEXT, false),
            new DocSchema.Variable("directory_pdf", "教辅目录", DocSchema.KIND_FILE, false));
        when(templateService.listAll()).thenReturn(List.of(template));
        when(regionService.listAll()).thenReturn(List.of(config));
        when(regionService.variablesOf(1L)).thenReturn(vars);
        when(regionService.parseVariables(config)).thenReturn(Map.of(
            "policy_text", "政策A",
            "directory_pdf", Map.of("url", "https://oss/c.pdf", "key", "k"),
            "legacy", "旧值"));
        when(qrCodeRepo.findDistinctCityDistrictPairs()).thenReturn(List.of());

        mockMvc.perform(get("/admin/doc-regions"))
            .andExpect(status().isOk())
            .andExpect(content().string(org.hamcrest.Matchers.containsString("兰州市 / 城关区")))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("未使用变量")))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("legacy")))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("查看文件")))
            .andExpect(content().string(containsString("multiple")))
            .andExpect(content().string(containsString(".pdf,.png,.jpg,.jpeg")));
    }

    @Test
    @DisplayName("创建时传递欢迎语")
    void 创建时传递欢迎语() throws Exception {
        ArgumentCaptor<DocRegionConfigService.SaveForm> captor =
            ArgumentCaptor.forClass(DocRegionConfigService.SaveForm.class);

        mockMvc.perform(post("/admin/doc-regions/create").with(csrf())
                .param("regionCity", "兰州市")
                .param("regionDistrict", "城关区")
                .param("templateId", "1")
                .param("enabled", "true")
                .param("welcomeText", "家长您好，请签署确认单"))
            .andExpect(status().is3xxRedirection());

        verify(regionService).create(captor.capture(), eq("admin"));
        assertThat(captor.getValue().welcomeText()).isEqualTo("家长您好，请签署确认单");
    }

    @Test
    @DisplayName("列表与编辑框渲染欢迎语")
    void 渲染欢迎语() throws Exception {
        // 超过 20 字：列表首列被 abbreviate 截断，完整文案只出现在编辑框 textarea 内，
        // 因此“完整文案存在”能真正验证 textarea 回填，而非被列表行凑巧满足。
        String welcome = "家长您好，请仔细阅读并签署学生自愿购买教辅材料确认书";
        DocTemplate template = DocTemplate.builder().id(1L).name("意向确认单").title("标题")
            .schemaJson("{\"sections\":[]}").build();
        DocRegionConfig config = DocRegionConfig.builder().id(1L)
            .regionCity("兰州市").regionDistrict("城关区").templateId(1L).enabled(true)
            .welcomeText(welcome).variables("{}").build();
        when(templateService.listAll()).thenReturn(List.of(template));
        when(regionService.listAll()).thenReturn(List.of(config));
        when(regionService.variablesOf(1L)).thenReturn(List.of());
        when(regionService.parseVariables(config)).thenReturn(Map.of());
        when(qrCodeRepo.findDistinctCityDistrictPairs()).thenReturn(List.of());

        mockMvc.perform(get("/admin/doc-regions"))
            .andExpect(status().isOk())
            .andExpect(content().string(containsString("name=\"welcomeText\"")))
            .andExpect(content().string(containsString("maxlength=\"500\"")))
            .andExpect(content().string(containsString("欢迎语：家长您好")))
            .andExpect(content().string(containsString(welcome)));
    }

    @Test
    @DisplayName("学校电话筛选渲染缺失提示")
    void 学校电话筛选渲染() throws Exception {
        when(templateService.listAll()).thenReturn(List.of());
        when(regionService.listAll()).thenReturn(List.of());
        when(qrCodeRepo.findDistinctCityDistrictPairs()).thenReturn(List.of());
        School school = School.builder().schoolId("s1").schoolName("城关一小")
            .regionCity("兰州市").regionDistrict("城关区").deleted(false).build();
        when(schoolRepo.findByRegionCityAndRegionDistrictAndDeletedFalseOrderBySchoolName("兰州市", "城关区"))
            .thenReturn(List.of(school));
        when(phoneService.findPhones(any())).thenReturn(Map.of());

        mockMvc.perform(get("/admin/doc-regions").param("city", "兰州市").param("district", "城关区"))
            .andExpect(status().isOk())
            .andExpect(content().string(org.hamcrest.Matchers.containsString("城关一小")))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("1 所学校未填写监督电话")));
    }

    @Test
    @DisplayName("创建时仅收集 var_ 前缀的文本变量")
    void 创建时收集文本变量() throws Exception {
        ArgumentCaptor<DocRegionConfigService.SaveForm> captor =
            ArgumentCaptor.forClass(DocRegionConfigService.SaveForm.class);

        mockMvc.perform(post("/admin/doc-regions/create").with(csrf())
                .param("regionCity", "兰州市")
                .param("regionDistrict", "城关区")
                .param("templateId", "1")
                .param("enabled", "true")
                .param("var_policy_text", "政策A")
                .param("var_bureau_supervision_phone", "0931-1234567")
                .param("other", "忽略"))
            .andExpect(status().is3xxRedirection());

        verify(regionService).create(captor.capture(), eq("admin"));
        assertThat(captor.getValue().textVars())
            .containsEntry("policy_text", "政策A")
            .containsEntry("bureau_supervision_phone", "0931-1234567")
            .doesNotContainKey("other");
        assertThat(captor.getValue().enabled()).isTrue();
        assertThat(captor.getValue().regionCity()).isEqualTo("兰州市");
    }

    @Test
    @DisplayName("按年级目录变量渲染已上传年级与未上传提示")
    void 按年级目录渲染() throws Exception {
        DocTemplate template = DocTemplate.builder().id(1L).name("意向确认单").title("标题")
            .schemaJson("{\"sections\":[]}").build();
        DocRegionConfig config = DocRegionConfig.builder().id(1L)
            .regionCity("兰州市").regionDistrict("城关区").templateId(1L).enabled(true)
            .variables("{\"directory_pdf\":{\"grades\":{\"一年级\":{\"url\":\"https://oss/g1.pdf\",\"key\":\"k1\"}}}}")
            .build();
        when(templateService.listAll()).thenReturn(List.of(template));
        when(regionService.listAll()).thenReturn(List.of(config));
        when(regionService.variablesOf(1L)).thenReturn(List.of(
            new DocSchema.Variable("directory_pdf", "教辅目录", DocSchema.KIND_FILE, true)));
        when(regionService.parseVariables(config)).thenReturn(Map.of(
            "directory_pdf", Map.of("grades", Map.of(
                "一年级", Map.of("url", "https://oss/g1.pdf", "key", "k1")))));
        when(schoolSelectionService.listGradesForRegion("兰州市", "城关区"))
            .thenReturn(List.of("一年级", "二年级"));
        when(qrCodeRepo.findDistinctCityDistrictPairs()).thenReturn(List.of());

        mockMvc.perform(get("/admin/doc-regions"))
            .andExpect(status().isOk())
            .andExpect(content().string(containsString("已上传")))
            .andExpect(content().string(containsString("一年级")))
            .andExpect(content().string(containsString("二年级")));
    }

    @Test
    @DisplayName("上传按年级目录传递多文件与 grade 参数")
    void 上传按年级传参() throws Exception {
        ArgumentCaptor<MultipartFile[]> captor = ArgumentCaptor.forClass(MultipartFile[].class);

        mockMvc.perform(multipart("/admin/doc-regions/1/upload-variable")
                .file(new MockMultipartFile("file", "g1.pdf", "application/pdf", new byte[]{1}))
                .file(new MockMultipartFile("file", "g2.png", "image/png", new byte[]{1}))
                .param("key", "directory_pdf").param("grade", "一年级").with(csrf()))
            .andExpect(status().is3xxRedirection());

        verify(regionService).uploadVariable(eq(1L), eq("directory_pdf"), eq("一年级"),
            captor.capture(), eq("admin"));
        assertThat(captor.getValue()).hasSize(2);
    }
}
