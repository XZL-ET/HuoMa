package com.bookstore.qrcode.controller;

import com.bookstore.qrcode.config.LoginSuccessHandler;
import com.bookstore.qrcode.config.SecurityConfig;
import com.bookstore.qrcode.entity.RegionWelcomeConfig;
import com.bookstore.qrcode.entity.School;
import com.bookstore.qrcode.repository.EmployeeRepository;
import com.bookstore.qrcode.repository.QrCodeRepository;
import com.bookstore.qrcode.repository.SchoolRepository;
import com.bookstore.qrcode.service.RegionWelcomeConfigService;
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

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.model;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

@WebMvcTest(RegionWelcomeController.class)
@Import(SecurityConfig.class)
@WithMockUser(roles = "ADMIN")
@DisplayName("地区欢迎语管理页：渲染、表单绑定与跳转提示")
class RegionWelcomeControllerRenderTest {

    @Autowired private MockMvc mockMvc;

    @MockBean private RegionWelcomeConfigService service;
    @MockBean private QrCodeRepository qrCodeRepo;
    @MockBean private SchoolRepository schoolRepo;
    @MockBean private EmployeeRepository employeeRepository;
    @MockBean(name = "rateLimitRedisTemplate") private StringRedisTemplate rateLimitRedisTemplate;
    @MockBean private LoginSuccessHandler loginSuccessHandler;

    private static MockMultipartFile cover() {
        return new MockMultipartFile("cover", "a.jpg", "image/jpeg", "img".getBytes());
    }

    @Test
    @DisplayName("GET 渲染列表并填充 configs/cities/districts")
    void listRendersModel() throws Exception {
        when(service.findAll()).thenReturn(Collections.emptyList());
        when(qrCodeRepo.findDistinctRegionCity()).thenReturn(List.of("佛山市"));
        when(qrCodeRepo.findDistinctRegionDistrict()).thenReturn(List.of("禅城区"));
        when(qrCodeRepo.findDistinctCityDistrictPairs())
            .thenReturn(Collections.singletonList(new Object[]{"佛山市", "禅城区"}));
        // 学校候选来自学校主数据表全量（未删除），而非已建活码的学校
        when(schoolRepo.findAllCityDistrictSchools())
            .thenReturn(Collections.singletonList(new Object[]{"佛山市", "禅城区", "SCH-A", "A校"}));

        mockMvc.perform(get("/admin/region-welcome"))
            .andExpect(status().isOk())
            .andExpect(view().name("admin/region-welcome"))
            .andExpect(model().attribute("configs", Collections.emptyList()))
            .andExpect(model().attribute("cities", List.of("佛山市")))
            .andExpect(model().attribute("districts", List.of("禅城区")))
            .andExpect(model().attribute("cityDistricts",
                Map.of("佛山市", List.of("禅城区"))))
            .andExpect(model().attribute("cityDistrictSchools",
                Map.of("佛山市", Map.of("禅城区",
                    List.of(Map.of("id", "SCH-A", "name", "A校"))))));
    }

    @Test
    @DisplayName("有数据时渲染行与每行编辑模态框")
    void listRendersRowAndEditModal() throws Exception {
        RegionWelcomeConfig cfg = RegionWelcomeConfig.builder()
            .id(9L)
            .regionCity("佛山市")
            .regionDistrict("禅城区")
            .welcomeText("家长您好")
            .mpTitle("卡片标题")
            .mpPage("pages/a/a")
            .mpCoverUrl("https://example.com/a.jpg")
            .enabled(true)
            .build();
        when(service.findAll()).thenReturn(List.of(cfg));
        when(service.mediaStatus(cfg)).thenReturn(RegionWelcomeConfigService.MediaStatus.VALID);
        when(service.videoMediaStatus(cfg)).thenReturn(RegionWelcomeConfigService.MediaStatus.MISSING);
        when(qrCodeRepo.findDistinctRegionCity()).thenReturn(Collections.emptyList());
        when(qrCodeRepo.findDistinctRegionDistrict()).thenReturn(Collections.emptyList());
        when(qrCodeRepo.findDistinctCityDistrictPairs()).thenReturn(Collections.emptyList());
        when(schoolRepo.findAllCityDistrictSchools()).thenReturn(Collections.emptyList());

        mockMvc.perform(get("/admin/region-welcome"))
            .andExpect(status().isOk())
            .andExpect(view().name("admin/region-welcome"))
            .andExpect(content().string(containsString("editModal-9")))
            .andExpect(content().string(containsString("佛山市")))
            .andExpect(content().string(containsString("bg-success")));
    }

    @Test
    @DisplayName("新增成功重定向列表并给已保存提示")
    void createRedirectsWithFlashMessage() throws Exception {
        when(service.create(any()))
            .thenReturn(new RegionWelcomeConfigService.SaveResult(new RegionWelcomeConfig(), false, false));

        mockMvc.perform(multipart("/admin/region-welcome/create")
                .file(cover())
                .param("regionCity", "佛山市")
                .param("regionDistrict", "禅城区")
                .param("mpTitle", "卡片")
                .param("enabled", "on")
                .with(csrf()))
            .andExpect(status().is3xxRedirection())
            .andExpect(redirectedUrl("/admin/region-welcome"))
            .andExpect(flash().attribute("message", containsString("已保存")));
    }

    @Test
    @DisplayName("新增时城市/区县/标题/封面/启用正确绑定进 ConfigForm")
    void createBindsFormFieldsAndCover() throws Exception {
        when(service.create(any()))
            .thenReturn(new RegionWelcomeConfigService.SaveResult(new RegionWelcomeConfig(), false, false));

        mockMvc.perform(multipart("/admin/region-welcome/create")
                .file(cover())
                .param("regionCity", "佛山市")
                .param("regionDistrict", "禅城区")
                .param("mpAppid", "wx-appid")
                .param("mpPage", "pages/a/a")
                .param("mpTitle", "卡片标题")
                .param("enabled", "on")
                .with(csrf()))
            .andExpect(status().is3xxRedirection());

        ArgumentCaptor<RegionWelcomeConfigService.ConfigForm> captor =
            ArgumentCaptor.forClass(RegionWelcomeConfigService.ConfigForm.class);
        verify(service).create(captor.capture());
        RegionWelcomeConfigService.ConfigForm form = captor.getValue();
        assertEquals("佛山市", form.regionCity());
        assertEquals("禅城区", form.regionDistrict());
        assertEquals("卡片标题", form.mpTitle());
        assertNotNull(form.cover());
        assertEquals("a.jpg", form.cover().getOriginalFilename());
        assertTrue(form.enabled());
    }

    @Test
    @DisplayName("新增绑定 schoolId，并由控制器按 schoolId 反查校名")
    void createBindsSchoolIdAndResolvesName() throws Exception {
        when(schoolRepo.findBySchoolIdAndDeletedFalse("SCH-A"))
            .thenReturn(Optional.of(School.builder()
                .schoolId("SCH-A").schoolName("A校")
                .regionCity("佛山市").regionDistrict("禅城区").build()));
        when(service.create(any()))
            .thenReturn(new RegionWelcomeConfigService.SaveResult(new RegionWelcomeConfig(), false, false));

        mockMvc.perform(multipart("/admin/region-welcome/create").with(csrf())
                .param("regionCity", "佛山市").param("regionDistrict", "禅城区")
                .param("schoolId", "SCH-A").param("enabled", "on"))
            .andExpect(status().is3xxRedirection());

        ArgumentCaptor<RegionWelcomeConfigService.ConfigForm> cap =
            ArgumentCaptor.forClass(RegionWelcomeConfigService.ConfigForm.class);
        verify(service).create(cap.capture());
        assertEquals(List.of(new RegionWelcomeConfigService.SchoolRef("SCH-A", "A校")),
            cap.getValue().schools());
    }

    @Test
    @DisplayName("新增可多选学校，均按主数据反查校名")
    void createBindsMultipleSchoolIds() throws Exception {
        when(schoolRepo.findBySchoolIdAndDeletedFalse("SCH-A"))
            .thenReturn(Optional.of(School.builder().schoolId("SCH-A").schoolName("A校").build()));
        when(schoolRepo.findBySchoolIdAndDeletedFalse("SCH-B"))
            .thenReturn(Optional.of(School.builder().schoolId("SCH-B").schoolName("B校").build()));
        when(service.create(any()))
            .thenReturn(new RegionWelcomeConfigService.SaveResult(new RegionWelcomeConfig(), false, false));

        mockMvc.perform(multipart("/admin/region-welcome/create").with(csrf())
                .param("regionCity", "佛山市").param("regionDistrict", "禅城区")
                .param("schoolId", "SCH-A").param("schoolId", "SCH-B").param("enabled", "on"))
            .andExpect(status().is3xxRedirection());

        ArgumentCaptor<RegionWelcomeConfigService.ConfigForm> cap =
            ArgumentCaptor.forClass(RegionWelcomeConfigService.ConfigForm.class);
        verify(service).create(cap.capture());
        assertEquals(List.of(
                new RegionWelcomeConfigService.SchoolRef("SCH-A", "A校"),
                new RegionWelcomeConfigService.SchoolRef("SCH-B", "B校")),
            cap.getValue().schools());
    }

    @Test
    @DisplayName("更新提交已删除/不存在的学校 → error flash，不调用 update")
    void updateUnknownSchoolGoesToFlashError() throws Exception {
        // 该学校主数据已删除（findBySchoolIdAndDeletedFalse 返回空）→ 拒绝保存
        when(schoolRepo.findBySchoolIdAndDeletedFalse("SCH-A")).thenReturn(Optional.empty());

        mockMvc.perform(multipart("/admin/region-welcome/7/update").with(csrf())
                .param("regionCity", "佛山市").param("regionDistrict", "禅城区")
                .param("schoolId", "SCH-A").param("enabled", "on"))
            .andExpect(status().is3xxRedirection())
            .andExpect(redirectedUrl("/admin/region-welcome"))
            .andExpect(flash().attribute("error", containsString("学校")));

        verify(service, never()).update(eq(7L), any());
    }

    @Test
    @DisplayName("提交不存在的 schoolId → error flash，不调用 create")
    void unknownSchoolIdGoesToFlashError() throws Exception {
        when(schoolRepo.findBySchoolIdAndDeletedFalse("SCH-Z")).thenReturn(Optional.empty());
        mockMvc.perform(multipart("/admin/region-welcome/create").with(csrf())
                .param("regionCity", "佛山市").param("regionDistrict", "禅城区").param("schoolId", "SCH-Z"))
            .andExpect(redirectedUrl("/admin/region-welcome"))
            .andExpect(flash().attribute("error", containsString("学校")));
        verify(service, never()).create(any());
    }

    @Test
    @DisplayName("校验异常写入精确的 error flash")
    void validationErrorGoesToFlashError() throws Exception {
        when(service.create(any())).thenThrow(new IllegalArgumentException("该区县已存在配置"));

        mockMvc.perform(multipart("/admin/region-welcome/create").with(csrf())
                .param("regionCity", "佛山市")
                .param("regionDistrict", "禅城区"))
            .andExpect(status().is3xxRedirection())
            .andExpect(redirectedUrl("/admin/region-welcome"))
            .andExpect(flash().attribute("error", "该区县已存在配置"));
    }

    @Test
    @DisplayName("素材上传失败时提示重新上传封面")
    void mediaUploadFailedShowsWarning() throws Exception {
        when(service.create(any()))
            .thenReturn(new RegionWelcomeConfigService.SaveResult(new RegionWelcomeConfig(), true, false));

        mockMvc.perform(multipart("/admin/region-welcome/create")
                .file(cover())
                .param("regionCity", "佛山市")
                .param("regionDistrict", "禅城区")
                .param("mpTitle", "卡片")
                .param("enabled", "on")
                .with(csrf()))
            .andExpect(redirectedUrl("/admin/region-welcome"))
            .andExpect(flash().attribute("message", containsString("素材上传失败")));
    }

    @Test
    @DisplayName("删除调用服务并提示已删除")
    void deleteInvokesService() throws Exception {
        mockMvc.perform(post("/admin/region-welcome/5/delete").with(csrf()))
            .andExpect(status().is3xxRedirection())
            .andExpect(redirectedUrl("/admin/region-welcome"))
            .andExpect(flash().attribute("message", containsString("已删除")));

        verify(service).delete(5L);
    }

    @Test
    @DisplayName("重新上传封面调用服务并提示成功")
    void reuploadInvokesService() throws Exception {
        when(service.reuploadCover(6L)).thenReturn(true);

        mockMvc.perform(post("/admin/region-welcome/6/reupload-cover").with(csrf()))
            .andExpect(status().is3xxRedirection())
            .andExpect(redirectedUrl("/admin/region-welcome"))
            .andExpect(flash().attribute("message", containsString("已重新上传")));

        verify(service).reuploadCover(6L);
    }

    @Test
    @DisplayName("更新调用服务并带正确 id 与表单")
    void updateInvokesService() throws Exception {
        when(service.update(eq(7L), any()))
            .thenReturn(new RegionWelcomeConfigService.SaveResult(new RegionWelcomeConfig(), false, false));

        mockMvc.perform(multipart("/admin/region-welcome/7/update").with(csrf())
                .param("regionCity", "佛山市")
                .param("regionDistrict", "禅城区")
                .param("enabled", "on"))
            .andExpect(status().is3xxRedirection())
            .andExpect(redirectedUrl("/admin/region-welcome"));

        verify(service).update(eq(7L), any());
    }

    @Test
    @DisplayName("配置不完整时显示提示，且无封面不显示重新上传")
    void incompleteConfigShowsBadgeAndHidesReupload() throws Exception {
        RegionWelcomeConfig cfg = RegionWelcomeConfig.builder()
            .id(12L)
            .regionCity("佛山市")
            .regionDistrict("禅城区")
            .mpAppid("wx1234567890abcdef")
            .mpTitle("卡片")
            .enabled(true)
            .build();
        when(service.findAll()).thenReturn(List.of(cfg));
        when(service.mediaStatus(cfg)).thenReturn(RegionWelcomeConfigService.MediaStatus.MISSING);
        when(service.videoMediaStatus(cfg)).thenReturn(RegionWelcomeConfigService.MediaStatus.MISSING);
        when(service.cardConfigIncomplete(cfg)).thenReturn(true);
        when(qrCodeRepo.findDistinctRegionCity()).thenReturn(Collections.emptyList());
        when(qrCodeRepo.findDistinctRegionDistrict()).thenReturn(Collections.emptyList());
        when(qrCodeRepo.findDistinctCityDistrictPairs()).thenReturn(Collections.emptyList());
        when(schoolRepo.findAllCityDistrictSchools()).thenReturn(Collections.emptyList());

        mockMvc.perform(get("/admin/region-welcome"))
            .andExpect(status().isOk())
            .andExpect(content().string(containsString("配置不完整")))
            .andExpect(content().string(not(containsString("🔄 重新上传封面"))));
    }

    @Test
    @DisplayName("新增绑定 video 文件进 ConfigForm")
    void createBindsVideo() throws Exception {
        when(service.create(any()))
            .thenReturn(new RegionWelcomeConfigService.SaveResult(new RegionWelcomeConfig(), false, false));
        MockMultipartFile video = new MockMultipartFile("video", "intro.mp4", "video/mp4", "v".getBytes());

        mockMvc.perform(multipart("/admin/region-welcome/create")
                .file(video)
                .param("regionCity", "佛山市").param("regionDistrict", "禅城区").param("enabled", "on")
                .with(csrf()))
            .andExpect(status().is3xxRedirection());

        ArgumentCaptor<RegionWelcomeConfigService.ConfigForm> cap =
            ArgumentCaptor.forClass(RegionWelcomeConfigService.ConfigForm.class);
        verify(service).create(cap.capture());
        assertNotNull(cap.getValue().video());
        assertEquals("intro.mp4", cap.getValue().video().getOriginalFilename());
    }

    @Test
    @DisplayName("重传视频调用服务并提示成功")
    void reuploadVideoInvokesService() throws Exception {
        when(service.reuploadVideo(6L)).thenReturn(true);

        mockMvc.perform(post("/admin/region-welcome/6/reupload-video").with(csrf()))
            .andExpect(status().is3xxRedirection())
            .andExpect(redirectedUrl("/admin/region-welcome"))
            .andExpect(flash().attribute("message", containsString("视频")));

        verify(service).reuploadVideo(6L);
    }

    @Test
    @DisplayName("删除视频调用服务并提示成功")
    void removeVideoInvokesService() throws Exception {
        when(service.removeVideo(6L)).thenReturn(true);

        mockMvc.perform(post("/admin/region-welcome/6/remove-video").with(csrf()))
            .andExpect(status().is3xxRedirection())
            .andExpect(redirectedUrl("/admin/region-welcome"))
            .andExpect(flash().attribute("message", containsString("视频")));

        verify(service).removeVideo(6L);
    }

    @Test
    @DisplayName("视频素材上传失败给出对应提示")
    void videoUploadFailedShowsWarning() throws Exception {
        when(service.create(any()))
            .thenReturn(new RegionWelcomeConfigService.SaveResult(new RegionWelcomeConfig(), false, true));

        mockMvc.perform(multipart("/admin/region-welcome/create").with(csrf())
                .param("regionCity", "佛山市").param("regionDistrict", "禅城区").param("enabled", "on"))
            .andExpect(redirectedUrl("/admin/region-welcome"))
            .andExpect(flash().attribute("message", containsString("视频")));
    }

    @Test
    @WithMockUser(roles = "USER")
    @DisplayName("非 admin 用户访问列表被拒绝")
    void nonAdminCannotAccess() throws Exception {
        mockMvc.perform(get("/admin/region-welcome"))
            .andExpect(status().isForbidden());
    }
}
