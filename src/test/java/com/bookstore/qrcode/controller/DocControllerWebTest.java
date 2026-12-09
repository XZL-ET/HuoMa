package com.bookstore.qrcode.controller;

import com.bookstore.qrcode.config.LoginSuccessHandler;
import com.bookstore.qrcode.config.SecurityConfig;
import com.bookstore.qrcode.entity.DocRegionConfig;
import com.bookstore.qrcode.entity.DocSubmission;
import com.bookstore.qrcode.entity.DocTemplate;
import com.bookstore.qrcode.entity.QrCode;
import com.bookstore.qrcode.entity.School;
import com.bookstore.qrcode.repository.DocSubmissionRepository;
import com.bookstore.qrcode.repository.EmployeeRepository;
import com.bookstore.qrcode.repository.QrCodeGroupRepository;
import com.bookstore.qrcode.repository.QrCodeRepository;
import com.bookstore.qrcode.repository.SchoolRepository;
import com.bookstore.qrcode.service.DocDocumentStorageService;
import com.bookstore.qrcode.service.DocLinkSigner;
import com.bookstore.qrcode.service.DocRegionConfigService;
import com.bookstore.qrcode.service.DocSubmissionService;
import com.bookstore.qrcode.service.DocTemplateService;
import com.bookstore.qrcode.service.SchoolSelectionService;
import com.bookstore.qrcode.service.SchoolSupervisionPhoneService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.web.servlet.MockMvc;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.model;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

/**
 * 文书家长端路由与匿名访问测试：填写页、成稿页、已签列表与学校信息接口。
 *
 * <p>覆盖签名缺失进入错误页、未启用地区回退旧收集表单、单份/多份已签跳转、
 * 学校信息接口匿名可访问、作废单 PDF 返回 404 以及四类页面可渲染。</p>
 */
@WebMvcTest(DocController.class)
@Import(SecurityConfig.class)
@DisplayName("文书家长页 — 路由与匿名访问")
class DocControllerWebTest {

    @Autowired private MockMvc mockMvc;

    @MockBean private DocSubmissionService submissionService;
    @MockBean private DocRegionConfigService regionConfigService;
    @MockBean private DocTemplateService templateService;
    @MockBean private DocSubmissionRepository submissionRepo;
    @MockBean private DocDocumentStorageService storageService;
    @MockBean private DocLinkSigner linkSigner;
    @MockBean private SchoolSupervisionPhoneService phoneService;
    @MockBean private SchoolSelectionService schoolSelectionService;
    @MockBean private SchoolRepository schoolRepo;
    @MockBean private QrCodeGroupRepository groupRepo;
    @MockBean private QrCodeRepository qrCodeRepo;
    @MockBean private LoginSuccessHandler loginSuccessHandler;
    @MockBean(name = "rateLimitRedisTemplate") private StringRedisTemplate rateLimitRedisTemplate;
    @MockBean private EmployeeRepository employeeRepo;

    private static QrCode qr() {
        return QrCode.builder().id(1L).schoolId("s1").schoolName("城关一小")
            .regionCity("兰州市").regionDistrict("城关区").build();
    }

    private static DocRegionConfig region() {
        return DocRegionConfig.builder().id(5L).regionCity("兰州市").regionDistrict("城关区")
            .templateId(9L).enabled(true).variables("{\"policy_text\":\"政策\"}").build();
    }

    private static DocTemplate template() {
        return DocTemplate.builder().id(9L).name("意向确认单").title("教辅材料自愿购买确认书")
            .subtitle("请核对信息并签字").schemaJson("{\"sections\":[]}").footerText("落款").build();
    }

    private static DocSubmission submission(Long id, String studentName, String token) {
        return DocSubmission.builder().id(id).viewToken(token).qrCodeId(1L).customerId(2L)
            .schoolName("城关一小").grade("一年级").className("2班")
            .templateSnapshot("{\"title\":\"教辅材料自愿购买确认书\",\"subtitle\":null,"
                + "\"footerText\":null,\"schema\":{\"sections\":[]}}")
            .fieldData("{\"studentName\":\"" + studentName + "\"}")
            .regionVarsSnapshot("{}").pdfKey("pdf-key").voided(false)
            .submittedAt(LocalDateTime.of(2026, 12, 4, 10, 30)).build();
    }

    @Test
    @DisplayName("缺少签名进入错误页（200）")
    void 缺少签名进入错误页() throws Exception {
        mockMvc.perform(get("/doc/1").param("c", "2"))
            .andExpect(status().isOk())
            .andExpect(view().name("doc/error"));
    }

    @Test
    @DisplayName("未启用地区重定向到原收集表单")
    void 未启用地区跳到原收集表单() throws Exception {
        when(linkSigner.verify(1L, 2L, "good")).thenReturn(true);
        when(qrCodeRepo.findById(1L)).thenReturn(Optional.of(qr()));
        when(regionConfigService.findEnabled("兰州市", "城关区")).thenReturn(Optional.empty());

        mockMvc.perform(get("/doc/1").param("c", "2").param("sig", "good"))
            .andExpect(status().is3xxRedirection())
            .andExpect(redirectedUrl("/form/1?c=2"));
    }

    @Test
    @DisplayName("已有一份提交重定向到成稿页")
    void 已有一份提交跳成稿页() throws Exception {
        when(linkSigner.verify(1L, 2L, "good")).thenReturn(true);
        when(qrCodeRepo.findById(1L)).thenReturn(Optional.of(qr()));
        when(regionConfigService.findEnabled("兰州市", "城关区")).thenReturn(Optional.of(region()));
        when(submissionRepo.findByCustomerIdAndQrCodeIdAndVoidedFalseOrderBySubmittedAtAsc(2L, 1L))
            .thenReturn(List.of(submission(11L, "张三", "tok")));

        mockMvc.perform(get("/doc/1").param("c", "2").param("sig", "good"))
            .andExpect(status().is3xxRedirection())
            .andExpect(redirectedUrl("/doc/signed/tok"));
    }

    @Test
    @DisplayName("多份提交展示已签列表")
    void 多份提交展示已签列表() throws Exception {
        when(linkSigner.verify(1L, 2L, "good")).thenReturn(true);
        when(qrCodeRepo.findById(1L)).thenReturn(Optional.of(qr()));
        when(regionConfigService.findEnabled("兰州市", "城关区")).thenReturn(Optional.of(region()));
        when(submissionRepo.findByCustomerIdAndQrCodeIdAndVoidedFalseOrderBySubmittedAtAsc(2L, 1L))
            .thenReturn(List.of(submission(11L, "张三", "tokA"), submission(12L, "李四", "tokB")));

        mockMvc.perform(get("/doc/1").param("c", "2").param("sig", "good"))
            .andExpect(status().isOk())
            .andExpect(view().name("doc/already-signed"))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("张三")))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("李四")))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("为另一位学生签署")));
    }

    @Test
    @DisplayName("填写页渲染（学校锁定）")
    void 填写页渲染() throws Exception {
        when(linkSigner.verify(1L, 2L, "good")).thenReturn(true);
        when(qrCodeRepo.findById(1L)).thenReturn(Optional.of(qr()));
        when(regionConfigService.findEnabled("兰州市", "城关区")).thenReturn(Optional.of(region()));
        when(templateService.get(9L)).thenReturn(template());
        when(submissionRepo.findByCustomerIdAndQrCodeIdAndVoidedFalseOrderBySubmittedAtAsc(2L, 1L))
            .thenReturn(List.of());
        when(schoolSelectionService.isCountyCode(org.mockito.ArgumentMatchers.any())).thenReturn(false);
        when(phoneService.findPhone("s1")).thenReturn(Optional.of("0931-1"));
        when(schoolSelectionService.listGradesForSchool("s1")).thenReturn(List.of("一年级", "二年级"));

        mockMvc.perform(get("/doc/1").param("c", "2").param("sig", "good"))
            .andExpect(status().isOk())
            .andExpect(view().name("doc/fill"))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("教辅材料自愿购买确认书")))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("城关一小")))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("0931-1")))
            // 顶部不再重复硬编码学校监督电话，只由模板第三节展示
            .andExpect(content().string(org.hamcrest.Matchers.not(
                org.hamcrest.Matchers.containsString("id=\"supervisionPhone\""))))
            // 交由脚本做逐字段校验，禁用浏览器原生气泡
            .andExpect(content().string(org.hamcrest.Matchers.containsString("novalidate")))
            // 签名画板占位提示
            .andExpect(content().string(org.hamcrest.Matchers.containsString("请在此处手写签名")))
            // 手机卡片布局与自定义按钮/签字画板
            .andExpect(content().string(org.hamcrest.Matchers.containsString("org-panel")))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("sign-wrap")))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("submit-btn")))
            // 教辅目录图片全屏预览浮层
            .andExpect(content().string(org.hamcrest.Matchers.containsString("id=\"catalogViewer\"")))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("catalog-viewer")))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("showCatalogViewer")));
    }

    @Test
    @DisplayName("再签时学校活码展示区内选校，默认本校")
    void 再签时学校活码展示区内选校() throws Exception {
        when(linkSigner.verify(1L, 2L, "good")).thenReturn(true);
        when(qrCodeRepo.findById(1L)).thenReturn(Optional.of(qr()));
        when(regionConfigService.findEnabled("兰州市", "城关区")).thenReturn(Optional.of(region()));
        when(templateService.get(9L)).thenReturn(template());
        when(submissionRepo.findByCustomerIdAndQrCodeIdAndVoidedFalseOrderBySubmittedAtAsc(2L, 1L))
            .thenReturn(List.of(submission(11L, "张三", "tok")));
        when(schoolSelectionService.isCountyCode(org.mockito.ArgumentMatchers.any())).thenReturn(false);
        when(phoneService.findPhone("s1")).thenReturn(Optional.of("0931-1"));
        when(schoolSelectionService.listGradesForSchool("s1")).thenReturn(List.of("一年级"));

        mockMvc.perform(get("/doc/1").param("c", "2").param("sig", "good").param("add", "1"))
            .andExpect(status().isOk())
            .andExpect(view().name("doc/fill"))
            .andExpect(model().attribute("addSchoolSwitch", true))
            .andExpect(content().string(containsString("data-add-school-switch=\"true\"")))
            .andExpect(content().string(containsString("id=\"stageButtons\"")))
            .andExpect(content().string(containsString("城关一小")));
    }

    @Test
    @DisplayName("首次签署学校活码不展示选校")
    void 首次签署学校活码不展示选校() throws Exception {
        when(linkSigner.verify(1L, 2L, "good")).thenReturn(true);
        when(qrCodeRepo.findById(1L)).thenReturn(Optional.of(qr()));
        when(regionConfigService.findEnabled("兰州市", "城关区")).thenReturn(Optional.of(region()));
        when(templateService.get(9L)).thenReturn(template());
        when(submissionRepo.findByCustomerIdAndQrCodeIdAndVoidedFalseOrderBySubmittedAtAsc(2L, 1L))
            .thenReturn(List.of());
        when(schoolSelectionService.isCountyCode(org.mockito.ArgumentMatchers.any())).thenReturn(false);
        when(phoneService.findPhone("s1")).thenReturn(Optional.of("0931-1"));
        when(schoolSelectionService.listGradesForSchool("s1")).thenReturn(List.of("一年级"));

        mockMvc.perform(get("/doc/1").param("c", "2").param("sig", "good"))
            .andExpect(status().isOk())
            .andExpect(view().name("doc/fill"))
            .andExpect(model().attribute("addSchoolSwitch", false))
            .andExpect(content().string(containsString("data-add-school-switch=\"false\"")))
            .andExpect(content().string(not(containsString("id=\"stageButtons\""))));
    }

    @Test
    @DisplayName("签名画布按设备像素比绘制并在重绘时保留笔迹")
    void 签名画布高分屏与笔迹保留() throws Exception {
        when(linkSigner.verify(1L, 2L, "good")).thenReturn(true);
        when(qrCodeRepo.findById(1L)).thenReturn(Optional.of(qr()));
        when(regionConfigService.findEnabled("兰州市", "城关区")).thenReturn(Optional.of(region()));
        when(templateService.get(9L)).thenReturn(template());
        when(submissionRepo.findByCustomerIdAndQrCodeIdAndVoidedFalseOrderBySubmittedAtAsc(2L, 1L))
            .thenReturn(List.of());
        when(schoolSelectionService.isCountyCode(org.mockito.ArgumentMatchers.any())).thenReturn(false);
        when(phoneService.findPhone("s1")).thenReturn(Optional.of("0931-1"));
        when(schoolSelectionService.listGradesForSchool("s1")).thenReturn(List.of("一年级"));

        mockMvc.perform(get("/doc/1").param("c", "2").param("sig", "good"))
            .andExpect(status().isOk())
            // 高分屏：按 devicePixelRatio 放大后端画布
            .andExpect(content().string(containsString("devicePixelRatio")))
            // 尺寸变化重绘时把原笔迹画回去，而不是清空
            .andExpect(content().string(containsString("drawImage")));
    }

    @Test
    @DisplayName("填写页透传按年级链接数据")
    void 填写页透传按年级数据() throws Exception {
        DocRegionConfig gradedRegion = DocRegionConfig.builder().id(5L)
            .regionCity("兰州市").regionDistrict("城关区").templateId(9L).enabled(true)
            .variables("{\"directory_pdf\":{\"grades\":{\"一年级\":{\"url\":\"https://oss/g1.pdf\",\"key\":\"k1\"}}}}")
            .build();
        DocTemplate gradedTemplate = DocTemplate.builder().id(9L).name("意向确认单")
            .title("教辅材料自愿购买确认书")
            .schemaJson("{\"sections\":[{\"blocks\":[{\"type\":\"link\",\"key\":\"directory_pdf\","
                + "\"label\":\"点击查看教辅目录\",\"byGrade\":true}]}]}")
            .build();
        when(linkSigner.verify(1L, 2L, "good")).thenReturn(true);
        when(qrCodeRepo.findById(1L)).thenReturn(Optional.of(qr()));
        when(regionConfigService.findEnabled("兰州市", "城关区")).thenReturn(Optional.of(gradedRegion));
        when(templateService.get(9L)).thenReturn(gradedTemplate);
        when(submissionRepo.findByCustomerIdAndQrCodeIdAndVoidedFalseOrderBySubmittedAtAsc(2L, 1L))
            .thenReturn(List.of());
        when(schoolSelectionService.isCountyCode(org.mockito.ArgumentMatchers.any())).thenReturn(false);
        when(phoneService.findPhone("s1")).thenReturn(Optional.of("0931-1"));
        when(schoolSelectionService.listGradesForSchool("s1")).thenReturn(List.of("一年级"));

        mockMvc.perform(get("/doc/1").param("c", "2").param("sig", "good"))
            .andExpect(status().isOk())
            .andExpect(view().name("doc/fill"))
            .andExpect(model().attribute("schemaJson", containsString("\"byGrade\":true")))
            .andExpect(model().attribute("regionVarsJson", containsString("\"grades\"")))
            .andExpect(content().string(containsString("updateGradedLinks")))
            .andExpect(content().string(containsString("该年级目录暂未上传")))
            // 年级列表重建可能把选中项重置为空，必须同步刷新按年级链接
            .andExpect(content().string(containsString("年级列表重建后刷新按年级链接")));
    }

    @Test
    @DisplayName("学校信息接口匿名可访问并返回电话年级")
    void 学校信息接口匿名可访问并返回电话年级() throws Exception {
        School school = School.builder().schoolId("s1").schoolName("城关一小")
            .regionCity("兰州市").regionDistrict("城关区").deleted(false).build();
        when(qrCodeRepo.findById(1L)).thenReturn(Optional.of(qr()));
        when(schoolRepo.findBySchoolIdAndDeletedFalse("s1")).thenReturn(Optional.of(school));
        when(phoneService.findPhone("s1")).thenReturn(Optional.of("0931-1"));
        when(schoolSelectionService.listGradesForSchool("s1")).thenReturn(List.of("一年级", "二年级"));

        mockMvc.perform(get("/api/doc/school-info")
                .param("qrCodeId", "1").param("schoolId", "s1"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.schoolId").value("s1"))
            .andExpect(jsonPath("$.schoolName").value("城关一小"))
            .andExpect(jsonPath("$.supervisionPhone").value("0931-1"))
            .andExpect(jsonPath("$.grades[0]").value("一年级"));
    }

    @Test
    @DisplayName("学校信息接口未解析到学校时不回显请求学校名")
    void 学校信息接口未解析到学校时不回显学校名() throws Exception {
        when(qrCodeRepo.findById(1L)).thenReturn(Optional.of(qr()));
        when(schoolRepo.findByRegionCityAndRegionDistrictAndDeletedFalseOrderBySchoolName("兰州市", "城关区"))
            .thenReturn(List.of());

        mockMvc.perform(get("/api/doc/school-info")
                .param("qrCodeId", "1").param("schoolName", "伪造学校名"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.schoolId").value(""))
            .andExpect(jsonPath("$.schoolName").value(""))
            .andExpect(jsonPath("$.supervisionPhone").value(""));
    }

    @Test
    @DisplayName("成稿页渲染标题与学生信息")
    void 成稿页渲染() throws Exception {
        when(submissionRepo.findByViewToken("tok"))
            .thenReturn(Optional.of(submission(11L, "张三", "tok")));

        mockMvc.perform(get("/doc/signed/tok"))
            .andExpect(status().isOk())
            .andExpect(view().name("doc/signed"))
            .andExpect(model().attribute("pdfReady", true))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("教辅材料自愿购买确认书")))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("张三")))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("查看/下载确认单")))
            // 与填写页一致的手机卡片样式
            .andExpect(content().string(org.hamcrest.Matchers.containsString("org-panel")))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("summary-row")))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("action-primary")));
    }

    @Test
    @DisplayName("成稿页显示家长姓名")
    void 成稿页显示家长姓名() throws Exception {
        DocSubmission submission = submission(11L, "张三", "tok");
        submission.setFieldData("{\"studentName\":\"张三\",\"parentName\":\"王五\"}");
        when(submissionRepo.findByViewToken("tok")).thenReturn(Optional.of(submission));
        when(linkSigner.sign(1L, 2L)).thenReturn("sig2");

        mockMvc.perform(get("/doc/signed/tok"))
            .andExpect(status().isOk())
            .andExpect(model().attribute("parentName", "王五"))
            .andExpect(content().string(containsString("家长姓名")))
            .andExpect(content().string(containsString("王五")));
    }

    @Test
    @DisplayName("成稿页 PDF 未就绪时显示生成中状态")
    void 成稿页PDF未就绪时显示生成中() throws Exception {
        DocSubmission submission = submission(11L, "张三", "tok");
        submission.setPdfKey(null);
        when(submissionRepo.findByViewToken("tok")).thenReturn(Optional.of(submission));

        mockMvc.perform(get("/doc/signed/tok"))
            .andExpect(status().isOk())
            .andExpect(view().name("doc/signed"))
            .andExpect(model().attribute("pdfReady", false))
            .andExpect(content().string(containsString("存档文件生成中")))
            .andExpect(content().string(not(containsString("查看/下载确认单"))));
    }

    @Test
    @DisplayName("有效成稿页带「为另一位学生签署」入口")
    void 成稿页带加签入口() throws Exception {
        when(submissionRepo.findByViewToken("tok"))
            .thenReturn(Optional.of(submission(11L, "张三", "tok")));
        when(linkSigner.sign(1L, 2L)).thenReturn("sig2");

        mockMvc.perform(get("/doc/signed/tok"))
            .andExpect(status().isOk())
            .andExpect(view().name("doc/signed"))
            .andExpect(model().attribute("addUrl", "/doc/1?c=2&sig=sig2&add=1"))
            .andExpect(content().string(containsString("为另一位学生签署")));
    }

    @Test
    @DisplayName("作废成稿页显示作废提示并给重新签署入口")
    void 作废成稿页() throws Exception {
        DocSubmission voided = submission(11L, "张三", "tok");
        voided.setVoided(true);
        when(submissionRepo.findByViewToken("tok")).thenReturn(Optional.of(voided));
        when(submissionRepo.findByCustomerIdAndQrCodeIdAndVoidedFalseOrderBySubmittedAtAsc(2L, 1L))
            .thenReturn(List.of());
        when(linkSigner.sign(1L, 2L)).thenReturn("sg");

        mockMvc.perform(get("/doc/signed/tok"))
            .andExpect(status().isOk())
            .andExpect(view().name("doc/signed"))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("已作废")))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("重新签署")));
    }

    @Test
    @DisplayName("作废单的 PDF 返回 404")
    void 作废单的PDF返回404() throws Exception {
        DocSubmission voided = submission(11L, "张三", "tok");
        voided.setVoided(true);
        when(submissionRepo.findByViewToken("tok")).thenReturn(Optional.of(voided));

        mockMvc.perform(get("/doc/signed/tok/file"))
            .andExpect(status().isNotFound());
    }
}
