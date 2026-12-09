package com.bookstore.qrcode.controller;

import com.bookstore.qrcode.config.LoginSuccessHandler;
import com.bookstore.qrcode.config.SecurityConfig;
import com.bookstore.qrcode.repository.EmployeeRepository;
import com.bookstore.qrcode.repository.SystemConfigRepository;
import com.bookstore.qrcode.service.FileStorageService;
import com.bookstore.qrcode.service.FormTemplateService;
import com.bookstore.qrcode.service.GradeTextbookCoverService;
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

import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.beans.HasPropertyWithValue.hasProperty;
import static org.mockito.ArgumentMatchers.any;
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

@WebMvcTest(FormTemplateController.class)
@Import(SecurityConfig.class)
@DisplayName("表单模板 — 年级封面图上传")
class FormTemplateControllerWebTest {

    @Autowired private MockMvc mockMvc;

    @MockBean private FormTemplateService templateService;
    @MockBean private SystemConfigRepository systemConfigRepo;
    @MockBean private GradeTextbookCoverService gradeTextbookCoverService;
    @MockBean private TagService tagService;
    @MockBean private FileStorageService fileStorageService;
    @MockBean(name = "rateLimitRedisTemplate") private StringRedisTemplate rateLimitRedisTemplate;
    @MockBean private LoginSuccessHandler loginSuccessHandler;
    @MockBean private EmployeeRepository employeeRepo;

    @Test
    @WithMockUser(roles = "ADMIN")
    @DisplayName("上传封面图 POST 无需 CSRF token（页面内 fetch 调用）")
    void uploadGradeCover_无需CSRF() throws Exception {
        MockMultipartFile file = new MockMultipartFile(
                "file", "cover.png", "image/png", new byte[]{1, 2, 3, 4});
        mockMvc.perform(multipart("/admin/form-templates/grade-cover")
                        .file(file)
                        .param("grade", "一年级"))
                .andExpect(status().isOk());
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    @DisplayName("删除封面图 POST 无需 CSRF token（页面内 fetch 调用）")
    void deleteGradeCover_无需CSRF() throws Exception {
        mockMvc.perform(post("/admin/form-templates/grade-cover/delete")
                        .param("grade", "一年级"))
                .andExpect(status().isOk());
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    @DisplayName("企微标签组候选接口 GET 返回 groups 字段")
    void wecomTagGroups_返回组名列表() throws Exception {
        when(tagService.listWecomGroupNames()).thenReturn(java.util.List.of("年级", "班级"));
        mockMvc.perform(get("/admin/form-templates/wecom-tag-groups"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.groups[0]").value("年级"))
                .andExpect(jsonPath("$.groups[1]").value("班级"));
    }

    private static final String FIELDS_JSON =
        "[{\"name\":\"studentName\",\"label\":\"学生姓名\",\"type\":\"text\",\"required\":true}]";
    private static final String TAG_MAPPING_JSON = "{\"studentName\":\"tag\"}";

    @Test
    @WithMockUser(roles = "ADMIN")
    @DisplayName("更新校验失败停留在编辑页并回填字段编排")
    void 更新校验失败停留编辑页() throws Exception {
        doThrow(new IllegalArgumentException("tag_mapping 引用了不存在的字段: gender"))
            .when(templateService).update(any(), any(), any(), any(), any(), any(), any(),
                any(), any(), any());

        mockMvc.perform(post("/admin/form-templates/1/update").with(csrf())
                .param("name", "学校通用表单")
                .param("subtitle", "请填写孩子信息")
                .param("fields", FIELDS_JSON)
                .param("tagMapping", TAG_MAPPING_JSON)
                .param("existingCardPicUrl", "https://oss.example/old.png"))
            .andExpect(status().isOk())
            .andExpect(view().name("admin/form-template-edit"))
            .andExpect(model().attribute("error", containsString("tag_mapping")))
            .andExpect(model().attribute("template", allOf(
                hasProperty("id", is(1L)),
                hasProperty("name", is("学校通用表单")),
                hasProperty("subtitle", is("请填写孩子信息")),
                hasProperty("fields", is(FIELDS_JSON)),
                hasProperty("tagMapping", is(TAG_MAPPING_JSON)))))
            .andExpect(content().string(containsString("studentName")))
            .andExpect(content().string(containsString("/admin/form-templates/1/update")))
            .andExpect(content().string(containsString("编辑表单模板")))
            .andExpect(content().string(containsString("学校通用表单")))
            .andExpect(content().string(containsString("请填写孩子信息")))
            .andExpect(content().string(containsString("https://oss.example/old.png")));
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    @DisplayName("新建校验失败停留在构建器并回填字段编排与新传图片")
    void 新建校验失败停留构建器() throws Exception {
        when(fileStorageService.store(any(), eq("card-pics"))).thenReturn("https://oss.example/new.png");
        doThrow(new IllegalArgumentException("字段 name 重复: studentName"))
            .when(templateService).create(any(), any(), any(), any(), any(), any(), any(),
                any(), any());

        mockMvc.perform(post("/admin/form-templates/create").with(csrf())
                .param("name", "学校通用表单")
                .param("subtitle", "请填写孩子信息")
                .param("fields", FIELDS_JSON)
                .param("tagMapping", TAG_MAPPING_JSON))
            .andExpect(status().isOk())
            .andExpect(view().name("admin/form-template-edit"))
            .andExpect(model().attribute("error", containsString("studentName")))
            .andExpect(model().attribute("template", allOf(
                hasProperty("name", is("学校通用表单")),
                hasProperty("fields", is(FIELDS_JSON)),
                hasProperty("tagMapping", is(TAG_MAPPING_JSON)),
                hasProperty("cardPicUrl", is("https://oss.example/new.png")))))
            .andExpect(content().string(containsString("studentName")))
            .andExpect(content().string(containsString("/admin/form-templates/create")))
            .andExpect(content().string(containsString("新建表单模板")))
            .andExpect(content().string(containsString("学校通用表单")))
            .andExpect(content().string(containsString("https://oss.example/new.png")));
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    @DisplayName("新建时未选新图片沿用已上传图片地址")
    void 新建沿用已上传图片() throws Exception {
        mockMvc.perform(post("/admin/form-templates/create").with(csrf())
                .param("name", "学校通用表单")
                .param("fields", FIELDS_JSON)
                .param("tagMapping", TAG_MAPPING_JSON)
                .param("existingCardPicUrl", "https://oss.example/old.png"))
            .andExpect(status().is3xxRedirection());

        verify(templateService).create(any(), any(), any(), any(), any(),
            eq("https://oss.example/old.png"), any(), any(), any());
    }
}
