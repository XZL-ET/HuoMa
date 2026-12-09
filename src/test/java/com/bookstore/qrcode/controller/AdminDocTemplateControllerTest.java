package com.bookstore.qrcode.controller;

import com.bookstore.qrcode.config.LoginSuccessHandler;
import com.bookstore.qrcode.config.SecurityConfig;
import com.bookstore.qrcode.entity.DocTemplate;
import com.bookstore.qrcode.repository.EmployeeRepository;
import com.bookstore.qrcode.service.DocTemplateService;
import com.bookstore.qrcode.service.FileStorageService;
import com.bookstore.qrcode.service.TagService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;

import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.model;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

/**
 * 文书模板后台控制器渲染用例。
 */
@WebMvcTest(AdminDocTemplateController.class)
@Import(SecurityConfig.class)
class AdminDocTemplateControllerTest {

    @Autowired private MockMvc mockMvc;

    @MockBean private DocTemplateService templateService;
    @MockBean private TagService tagService;
    @MockBean private FileStorageService fileStorageService;
    @MockBean private LoginSuccessHandler loginSuccessHandler;
    @MockBean private EmployeeRepository employeeRepo;
    @MockBean(name = "rateLimitRedisTemplate") private StringRedisTemplate rateLimitRedisTemplate;

    private static final String SCHEMA = """
      {"sections":[{"title":"一、基本信息","blocks":[
        {"type":"field","name":"studentName","label":"学生姓名","input":"text","required":true,"maxLength":200}
      ]}]}
      """;

    @Test
    @WithMockUser(roles = "ADMIN")
    @DisplayName("管理员访问模板列表返回列表视图")
    void 列表页返回视图() throws Exception {
        when(templateService.listAll()).thenReturn(List.of(
            DocTemplate.builder().id(1L).name("意向确认单").title("确认书").schemaJson(SCHEMA).build()));

        mockMvc.perform(get("/admin/doc-templates"))
            .andExpect(status().isOk())
            .andExpect(view().name("admin/doc-templates"))
            .andExpect(model().attributeExists("templates"));
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    @DisplayName("编辑页注入 templatesJson/schemaJson/tagGroups")
    void 编辑页注入构建器数据() throws Exception {
        DocTemplate template = DocTemplate.builder()
            .id(1L).name("意向确认单").title("确认书").schemaJson(SCHEMA).build();
        when(templateService.get(1L)).thenReturn(template);
        when(templateService.listAll()).thenReturn(List.of(template));
        when(tagService.listWecomGroupNames()).thenReturn(List.of("年级", "班级"));

        mockMvc.perform(get("/admin/doc-templates/1/edit"))
            .andExpect(status().isOk())
            .andExpect(view().name("admin/doc-template-edit"))
            .andExpect(model().attribute("schemaJson", SCHEMA))
            .andExpect(model().attributeExists("templatesJson"))
            .andExpect(model().attribute("tagGroups", List.of("年级", "班级")))
            // 模板可被 Thymeleaf 渲染（构建器脚本、说明卡片与标签候选就位）
            .andExpect(content().string(containsString("高级 JSON")))
            .andExpect(content().string(containsString("wecomTagGroups")))
            .andExpect(content().string(containsString("添加什么内容")))
            .andExpect(content().string(containsString("家长填写项")))
            .andExpect(content().string(containsString("标准字段（学校/年级/班级）")))
            .andExpect(content().string(containsString("按年级区分")));
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    @DisplayName("更新校验失败停留在编辑页并回填提交内容")
    void 更新校验失败停留编辑页() throws Exception {
        doThrow(new IllegalArgumentException(
            "按年级的文件链接需要必填的标准年级字段（name=grade, input=standard, required=true）"))
            .when(templateService).update(any(), any(), any(), any(), any(), any(), any(),
                any(), any(), any(), any());
        when(templateService.listAll()).thenReturn(List.of());
        when(tagService.listWecomGroupNames()).thenReturn(List.of());

        mockMvc.perform(post("/admin/doc-templates/1/update").with(csrf())
                .param("name", "意向确认单")
                .param("title", "教辅材料自愿购买确认书")
                .param("schemaJson", SCHEMA)
                .param("subtitle", "2026 秋季")
                .param("footerText", "甘肃省新华书店"))
            .andExpect(status().isOk())
            .andExpect(view().name("admin/doc-template-edit"))
            .andExpect(model().attribute("error", containsString("按年级的文件链接需要必填的标准年级字段")))
            .andExpect(model().attribute("schemaJson", SCHEMA))
            .andExpect(content().string(containsString("按年级的文件链接需要必填的标准年级字段")))
            .andExpect(content().string(containsString("/admin/doc-templates/1/update")))
            .andExpect(content().string(containsString("编辑文书模板")))
            .andExpect(content().string(containsString("教辅材料自愿购买确认书")))
            .andExpect(content().string(containsString("2026 秋季")));
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    @DisplayName("新建校验失败停留在构建器并回填提交内容")
    void 新建校验失败停留构建器() throws Exception {
        doThrow(new IllegalArgumentException("模板缺少学生姓名文本字段 studentName（input=text）"))
            .when(templateService).create(any(), any(), any(), any(), any(), any(), any(),
                any(), any(), any());
        when(templateService.listAll()).thenReturn(List.of());
        when(tagService.listWecomGroupNames()).thenReturn(List.of());

        mockMvc.perform(post("/admin/doc-templates/create").with(csrf())
                .param("name", "意向确认单")
                .param("title", "教辅材料自愿购买确认书")
                .param("schemaJson", SCHEMA)
                .param("subtitle", "2026 秋季"))
            .andExpect(status().isOk())
            .andExpect(view().name("admin/doc-template-edit"))
            .andExpect(model().attribute("error", containsString("studentName")))
            .andExpect(model().attribute("schemaJson", SCHEMA))
            .andExpect(content().string(containsString("模板缺少学生姓名文本字段")))
            .andExpect(content().string(containsString("/admin/doc-templates/create")))
            .andExpect(content().string(containsString("新建文书模板")))
            .andExpect(content().string(containsString("教辅材料自愿购买确认书")))
            .andExpect(content().string(containsString("2026 秋季")));
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    @DisplayName("新建上传卡片图片按存储 URL 保存")
    void 新建上传卡片图片按存储URL保存() throws Exception {
        when(fileStorageService.store(any(), anyString())).thenReturn("https://oss/card-pics/abc.png");
        MockMultipartFile pic = new MockMultipartFile(
            "cardPicFile", "card.png", "image/png", new byte[]{1, 2, 3});

        mockMvc.perform(multipart("/admin/doc-templates/create").file(pic).with(csrf())
                .param("name", "意向确认单")
                .param("title", "教辅材料自愿购买确认书")
                .param("schemaJson", SCHEMA))
            .andExpect(status().is3xxRedirection());

        verify(templateService).create(eq("意向确认单"), any(), eq("教辅材料自愿购买确认书"),
            any(), any(), any(), eq("https://oss/card-pics/abc.png"), any(), any(), any());
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    @DisplayName("更新未上传新图时保留已有卡片图片")
    void 更新未上传新图时保留已有URL() throws Exception {
        when(fileStorageService.store(any(), anyString())).thenReturn(null);

        mockMvc.perform(multipart("/admin/doc-templates/1/update").with(csrf())
                .param("name", "意向确认单")
                .param("title", "教辅材料自愿购买确认书")
                .param("schemaJson", SCHEMA)
                .param("existingCardPicUrl", "https://oss/card-pics/old.png"))
            .andExpect(status().is3xxRedirection());

        verify(templateService).update(eq(1L), eq("意向确认单"), any(), eq("教辅材料自愿购买确认书"),
            any(), any(), any(), eq("https://oss/card-pics/old.png"), any(), any(), any());
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    @DisplayName("更新上传新图优先于已有图片")
    void 更新上传新图优先() throws Exception {
        when(fileStorageService.store(any(), anyString())).thenReturn("https://oss/card-pics/new.png");
        MockMultipartFile pic = new MockMultipartFile(
            "cardPicFile", "card.png", "image/png", new byte[]{1});

        mockMvc.perform(multipart("/admin/doc-templates/1/update").file(pic).with(csrf())
                .param("name", "意向确认单")
                .param("title", "教辅材料自愿购买确认书")
                .param("schemaJson", SCHEMA)
                .param("existingCardPicUrl", "https://oss/card-pics/old.png"))
            .andExpect(status().is3xxRedirection());

        verify(templateService).update(eq(1L), eq("意向确认单"), any(), eq("教辅材料自愿购买确认书"),
            any(), any(), any(), eq("https://oss/card-pics/new.png"), any(), any(), any());
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    @DisplayName("编辑页渲染卡片图片上传控件与已有图片")
    void 编辑页渲染卡片图片上传控件() throws Exception {
        DocTemplate template = DocTemplate.builder()
            .id(1L).name("意向确认单").title("确认书").schemaJson(SCHEMA)
            .cardPicUrl("https://oss/card-pics/old.png").build();
        when(templateService.get(1L)).thenReturn(template);
        when(templateService.listAll()).thenReturn(List.of(template));
        when(tagService.listWecomGroupNames()).thenReturn(List.of());

        mockMvc.perform(get("/admin/doc-templates/1/edit"))
            .andExpect(status().isOk())
            .andExpect(content().string(containsString("enctype=\"multipart/form-data\"")))
            .andExpect(content().string(containsString("name=\"cardPicFile\"")))
            .andExpect(content().string(containsString("name=\"existingCardPicUrl\"")))
            .andExpect(content().string(containsString("https://oss/card-pics/old.png")));
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    @DisplayName("标签组候选接口返回 groups")
    void 标签组接口返回groups() throws Exception {
        when(tagService.listWecomGroupNames()).thenReturn(List.of("年级"));

        mockMvc.perform(get("/admin/doc-templates/wecom-tag-groups"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.groups[0]").value("年级"));
    }
}
