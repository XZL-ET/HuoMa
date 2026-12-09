package com.bookstore.qrcode.service;

import com.bookstore.qrcode.dto.DocSchema;
import com.bookstore.qrcode.entity.DocRegionConfig;
import com.bookstore.qrcode.entity.DocTemplate;
import com.bookstore.qrcode.repository.DocRegionConfigRepository;
import com.bookstore.qrcode.repository.DocTemplateRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * DocRegionConfigService 用例：按模板声明推导变量、保留未使用旧值、同市区县唯一、目录上传。
 */
@ExtendWith(MockitoExtension.class)
class DocRegionConfigServiceTest {

    @Mock private DocRegionConfigRepository regionRepo;
    @Mock private DocTemplateRepository templateRepo;
    @Mock private DocDocumentStorageService storageService;
    @Mock private DocCatalogImageConverter catalogImageConverter;
    @Mock private OperationLogService operationLogService;
    @Mock private SchoolSelectionService schoolSelectionService;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private DocRegionConfigService service;

    private static final String SCHEMA = """
      {"sections":[
        {"title":"一、政策与信息","blocks":[
          {"type":"field","name":"studentName","label":"学生姓名","input":"text","required":true},
          {"type":"regionText","key":"policy_text","label":"政策正文"},
          {"type":"link","key":"directory_pdf","label":"教辅目录"},
          {"type":"readonly","label":"教育局监督电话","source":"bureau_supervision_phone"}
        ]}
      ]}
      """;

    private static final String BY_GRADE_SCHEMA = """
      {"sections":[{"title":"一","blocks":[
        {"type":"field","name":"grade","label":"年级","input":"standard","required":true},
        {"type":"field","name":"studentName","label":"学生姓名","input":"text","required":true},
        {"type":"link","key":"directory_pdf","label":"教辅目录","byGrade":true}
      ]}]}
      """;

    @BeforeEach
    void setUp() {
        service = new DocRegionConfigService(regionRepo, templateRepo,
            new DocSchemaParser(objectMapper), storageService, catalogImageConverter,
            operationLogService, objectMapper, schoolSelectionService);
        lenient().when(templateRepo.findById(1L)).thenReturn(Optional.of(template(1L)));
        lenient().when(regionRepo.save(any(DocRegionConfig.class)))
            .thenAnswer(inv -> inv.getArgument(0));
        lenient().when(catalogImageConverter.convert(any())).thenReturn(List.of(new byte[]{9}));
        lenient().when(storageService.storeCatalogImage(any(), anyString()))
            .thenReturn(new FileStorageService.StoredFile(
                "https://oss/page.png", "doc-catalogs/page.png"));
    }

    private static DocTemplate template(Long id) {
        return DocTemplate.builder().id(id).name("意向确认单").title("标题").schemaJson(SCHEMA).build();
    }

    @Test
    @DisplayName("变量按模板声明顺序推导，readonly 用 source 作为 key")
    void 变量按模板声明推导() {
        assertThat(service.variablesOf(1L)).extracting(DocSchema.Variable::key)
            .containsExactly("policy_text", "directory_pdf", "bureau_supervision_phone");
        assertThat(service.variablesOf(1L)).extracting(DocSchema.Variable::kind)
            .containsExactly(DocSchema.KIND_TEXT, DocSchema.KIND_FILE, DocSchema.KIND_PHONE);
    }

    @Test
    @DisplayName("更新模板变量不删除未使用旧值，仅覆盖本次文本变量")
    void 更新模板变量不删除未使用旧值() {
        DocRegionConfig existing = DocRegionConfig.builder()
            .id(1L).regionCity("兰州市").regionDistrict("城关区").templateId(1L).enabled(true)
            .variables("{\"policy_text\":\"旧政策\",\"legacy\":\"保留\"}")
            .build();
        when(regionRepo.findById(1L)).thenReturn(Optional.of(existing));
        when(regionRepo.existsByRegionCityAndRegionDistrictAndIdNot("兰州市", "城关区", 1L))
            .thenReturn(false);

        DocRegionConfig saved = service.update(1L,
            new DocRegionConfigService.SaveForm("兰州市", "城关区", 1L, true, null,
                Map.of("policy_text", "新政策", "unknown_key", "忽略")),
            "admin");

        Map<String, Object> vars = service.parseVariables(saved);
        assertThat(vars).containsEntry("policy_text", "新政策")
            .containsEntry("legacy", "保留")
            .doesNotContainKey("unknown_key");
        verify(operationLogService).log(eq("admin"), eq("update"), eq("doc_region"), eq("1"), anyString());
    }

    @Test
    @DisplayName("同市区县不可重复")
    void 同市区县不可重复() {
        when(regionRepo.existsByRegionCityAndRegionDistrictAndIdNot(anyString(), anyString(), anyLong()))
            .thenReturn(true);

        assertThatThrownBy(() -> service.create(
            new DocRegionConfigService.SaveForm("兰州市", "城关区", 1L, true, null, Map.of()), "admin"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("已存在");

        verify(regionRepo, never()).save(any());
        verify(operationLogService, never()).log(anyString(), anyString(), anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("创建时仅保存模板声明的文本/电话变量")
    void 创建时仅保存声明变量() {
        when(regionRepo.existsByRegionCityAndRegionDistrictAndIdNot("兰州市", "城关区", -1L))
            .thenReturn(false);

        DocRegionConfig saved = service.create(new DocRegionConfigService.SaveForm(
            "兰州市", "城关区", 1L, true, null,
            Map.of("policy_text", "政策A", "bureau_supervision_phone", "0931-1234567",
                "directory_pdf", "不是文本", "unknown", "忽略")), "admin");

        Map<String, Object> vars = service.parseVariables(saved);
        assertThat(vars).containsEntry("policy_text", "政策A")
            .containsEntry("bureau_supervision_phone", "0931-1234567")
            .doesNotContainKeys("directory_pdf", "unknown");
        verify(operationLogService).log(eq("admin"), eq("create"), eq("doc_region"), anyString(), anyString());
    }

    @Test
    @DisplayName("创建保存欢迎语并去除首尾空白")
    void 创建保存欢迎语() {
        when(regionRepo.existsByRegionCityAndRegionDistrictAndIdNot("兰州市", "城关区", -1L))
            .thenReturn(false);

        DocRegionConfig saved = service.create(new DocRegionConfigService.SaveForm(
            "兰州市", "城关区", 1L, true, "  家长您好  ", Map.of()), "admin");

        assertThat(saved.getWelcomeText()).isEqualTo("家长您好");
    }

    @Test
    @DisplayName("欢迎语仅空白视为未配置")
    void 欢迎语空白视为未配置() {
        when(regionRepo.existsByRegionCityAndRegionDistrictAndIdNot("兰州市", "城关区", -1L))
            .thenReturn(false);

        DocRegionConfig saved = service.create(new DocRegionConfigService.SaveForm(
            "兰州市", "城关区", 1L, true, "   ", Map.of()), "admin");

        assertThat(saved.getWelcomeText()).isNull();
    }

    @Test
    @DisplayName("欢迎语超过 500 字被拒绝且不落库")
    void 欢迎语超长被拒绝() {
        assertThatThrownBy(() -> service.create(new DocRegionConfigService.SaveForm(
            "兰州市", "城关区", 1L, true, "字".repeat(501), Map.of()), "admin"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("500");

        verify(regionRepo, never()).save(any());
    }

    @Test
    @DisplayName("欢迎语恰好 500 字允许保存")
    void 欢迎语五百字允许() {
        when(regionRepo.existsByRegionCityAndRegionDistrictAndIdNot("兰州市", "城关区", -1L))
            .thenReturn(false);
        String text = "字".repeat(500);

        DocRegionConfig saved = service.create(new DocRegionConfigService.SaveForm(
            "兰州市", "城关区", 1L, true, text, Map.of()), "admin");

        assertThat(saved.getWelcomeText()).hasSize(500).isEqualTo(text);
        verify(regionRepo).save(any(DocRegionConfig.class));
    }

    @Test
    @DisplayName("更新可清空欢迎语")
    void 更新清空欢迎语() {
        DocRegionConfig existing = DocRegionConfig.builder()
            .id(1L).regionCity("兰州市").regionDistrict("城关区").templateId(1L).enabled(true)
            .welcomeText("旧欢迎语").build();
        when(regionRepo.findById(1L)).thenReturn(Optional.of(existing));
        when(regionRepo.existsByRegionCityAndRegionDistrictAndIdNot("兰州市", "城关区", 1L))
            .thenReturn(false);

        DocRegionConfig saved = service.update(1L, new DocRegionConfigService.SaveForm(
            "兰州市", "城关区", 1L, true, "", Map.of()), "admin");

        assertThat(saved.getWelcomeText()).isNull();
    }

    private static MultipartFile pdf(String name) {
        return new MockMultipartFile("file", name, "application/pdf", new byte[]{1});
    }

    private static MultipartFile image(String name) {
        return new MockMultipartFile("file", name, "image/png", new byte[]{1});
    }

    private static DocRegionConfig region(Long id, Long templateId) {
        return DocRegionConfig.builder()
            .id(id).regionCity("兰州市").regionDistrict("城关区").templateId(templateId).enabled(true).build();
    }

    @Test
    @DisplayName("上传目录 PDF 写入 {url,key,images}，旧变量保留")
    void 上传目录PDF写入url与key() {
        DocRegionConfig existing = DocRegionConfig.builder()
            .id(1L).regionCity("兰州市").regionDistrict("城关区").templateId(1L).enabled(true)
            .variables("{\"policy_text\":\"政策A\"}")
            .build();
        when(regionRepo.findById(1L)).thenReturn(Optional.of(existing));
        when(storageService.storeCatalog(any()))
            .thenReturn(new FileStorageService.StoredFile("https://oss/cat.pdf", "doc-catalogs/cat.pdf"));

        DocRegionConfig saved = service.uploadVariable(1L, "directory_pdf", null,
            new MultipartFile[]{pdf("目录.PDF")}, "admin");

        Map<String, Object> vars = service.parseVariables(saved);
        assertThat(vars).containsEntry("policy_text", "政策A");
        @SuppressWarnings("unchecked")
        Map<String, Object> fileVar = (Map<String, Object>) vars.get("directory_pdf");
        assertThat(fileVar).containsEntry("url", "https://oss/cat.pdf")
            .containsEntry("key", "doc-catalogs/cat.pdf");
        assertThat((List<?>) fileVar.get("images")).hasSize(1);
    }

    @Test
    @DisplayName("上传非法类型或未声明的变量被拒绝")
    void 上传非法文件被拒绝() {
        DocRegionConfig existing = DocRegionConfig.builder()
            .id(1L).regionCity("兰州市").regionDistrict("城关区").templateId(1L).enabled(true).build();
        when(regionRepo.findById(1L)).thenReturn(Optional.of(existing));

        MultipartFile gif = new MockMultipartFile("file", "目录.gif", "image/gif", new byte[]{1});
        assertThatThrownBy(() -> service.uploadVariable(1L, "directory_pdf", null,
            new MultipartFile[]{gif}, "admin"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("PDF 或 JPG/PNG");

        assertThatThrownBy(() -> service.uploadVariable(1L, "policy_text", null,
            new MultipartFile[]{pdf("目录.pdf")}, "admin"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("文件");

        verify(storageService, never()).storeCatalog(any());
        verify(storageService, never()).storeCatalogImage(any(), anyString());
    }

    @Test
    @DisplayName("目录 PDF 恰好 20MB 时允许上传")
    void 目录PDF刚好20MB允许() throws Exception {
        DocRegionConfig existing = DocRegionConfig.builder()
            .id(1L).regionCity("兰州市").regionDistrict("城关区").templateId(1L).enabled(true).build();
        when(regionRepo.findById(1L)).thenReturn(Optional.of(existing));
        when(storageService.storeCatalog(any()))
            .thenReturn(new FileStorageService.StoredFile("https://oss/cat.pdf", "doc-catalogs/cat.pdf"));
        MultipartFile file = mock(MultipartFile.class);
        when(file.isEmpty()).thenReturn(false);
        when(file.getOriginalFilename()).thenReturn("目录.pdf");
        when(file.getSize()).thenReturn(DocRegionConfigService.MAX_CATALOG_BYTES);
        when(file.getBytes()).thenReturn(new byte[]{1});

        DocRegionConfig saved = service.uploadVariable(1L, "directory_pdf", null,
            new MultipartFile[]{file}, "admin");

        assertThat(service.parseVariables(saved)).containsKey("directory_pdf");
        verify(storageService).storeCatalog(any());
    }

    @Test
    @DisplayName("目录 PDF 超过 20MB 被拒绝，不落库")
    void 目录PDF超过20MB被拒绝() {
        DocRegionConfig existing = DocRegionConfig.builder()
            .id(1L).regionCity("兰州市").regionDistrict("城关区").templateId(1L).enabled(true).build();
        when(regionRepo.findById(1L)).thenReturn(Optional.of(existing));
        MultipartFile file = mock(MultipartFile.class);
        when(file.isEmpty()).thenReturn(false);
        when(file.getOriginalFilename()).thenReturn("目录.pdf");
        when(file.getSize()).thenReturn(DocRegionConfigService.MAX_CATALOG_BYTES + 1);

        assertThatThrownBy(() -> service.uploadVariable(1L, "directory_pdf", null,
            new MultipartFile[]{file}, "admin"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("20MB");

        verify(storageService, never()).storeCatalog(any());
        verify(regionRepo, never()).save(any());
    }

    @Test
    @DisplayName("上传 PDF：存 PDF 并逐页存 PNG，变量含 images")
    void 上传PDF转图并记录images() {
        when(regionRepo.findById(1L)).thenReturn(Optional.of(region(1L, 1L)));
        when(catalogImageConverter.convert(any())).thenReturn(List.of(new byte[]{9}, new byte[]{8}));
        when(storageService.storeCatalog(any()))
            .thenReturn(new FileStorageService.StoredFile("https://oss/cat.pdf", "doc-catalogs/cat.pdf"));
        when(storageService.storeCatalogImage(any(), eq("png")))
            .thenReturn(new FileStorageService.StoredFile("https://oss/p1.png", "doc-catalogs/p1.png"))
            .thenReturn(new FileStorageService.StoredFile("https://oss/p2.png", "doc-catalogs/p2.png"));

        DocRegionConfig saved = service.uploadVariable(1L, "directory_pdf", null,
            new MultipartFile[]{pdf("目录.PDF")}, "admin");

        @SuppressWarnings("unchecked")
        Map<String, Object> var = (Map<String, Object>) service.parseVariables(saved).get("directory_pdf");
        assertThat(var).containsEntry("url", "https://oss/cat.pdf");
        assertThat((List<?>) var.get("images")).hasSize(2);
        verify(storageService).storeCatalog(any());
        verify(storageService, org.mockito.Mockito.times(2)).storeCatalogImage(any(), eq("png"));
    }

    @Test
    @DisplayName("直接上传多张图片：不转换，url 取首张，images 全量")
    void 直接上传图片() {
        when(regionRepo.findById(1L)).thenReturn(Optional.of(region(1L, 1L)));
        when(storageService.storeCatalogImage(any(), eq("png")))
            .thenReturn(new FileStorageService.StoredFile("https://oss/p1.png", "doc-catalogs/p1.png"))
            .thenReturn(new FileStorageService.StoredFile("https://oss/p2.png", "doc-catalogs/p2.png"));

        DocRegionConfig saved = service.uploadVariable(1L, "directory_pdf", null,
            new MultipartFile[]{image("1.png"), image("2.png")}, "admin");

        @SuppressWarnings("unchecked")
        Map<String, Object> var = (Map<String, Object>) service.parseVariables(saved).get("directory_pdf");
        assertThat(var).containsEntry("url", "https://oss/p1.png")
            .containsEntry("key", "doc-catalogs/p1.png");
        assertThat((List<?>) var.get("images")).hasSize(2);
        verify(catalogImageConverter, never()).convert(any());
        verify(storageService, never()).storeCatalog(any());
    }

    @Test
    @DisplayName("PDF 与图片混合被拒绝，不落库")
    void 混合上传被拒绝() {
        when(regionRepo.findById(1L)).thenReturn(Optional.of(region(1L, 1L)));

        assertThatThrownBy(() -> service.uploadVariable(1L, "directory_pdf", null,
            new MultipartFile[]{pdf("a.pdf"), image("b.png")}, "admin"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("不能同时包含");

        verify(storageService, never()).storeCatalog(any());
        verify(storageService, never()).storeCatalogImage(any(), anyString());
        verify(regionRepo, never()).save(any());
    }

    @Test
    @DisplayName("图片超过 30 张被拒绝")
    void 图片过多被拒绝() {
        when(regionRepo.findById(1L)).thenReturn(Optional.of(region(1L, 1L)));
        MultipartFile[] files = new MultipartFile[31];
        for (int i = 0; i < files.length; i++) {
            files[i] = image(i + ".png");
        }

        assertThatThrownBy(() -> service.uploadVariable(1L, "directory_pdf", null, files, "admin"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("30");

        verify(storageService, never()).storeCatalogImage(any(), anyString());
    }

    @Test
    @DisplayName("转换失败不存对象、不写变量")
    void 转换失败不落库() {
        when(regionRepo.findById(1L)).thenReturn(Optional.of(region(1L, 1L)));
        when(catalogImageConverter.convert(any()))
            .thenThrow(new IllegalArgumentException("目录 PDF 无法解析，请确认文件未加密或损坏"));

        assertThatThrownBy(() -> service.uploadVariable(1L, "directory_pdf", null,
            new MultipartFile[]{pdf("x.pdf")}, "admin"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("无法解析");

        verify(storageService, never()).storeCatalog(any());
        verify(storageService, never()).storeCatalogImage(any(), anyString());
        verify(regionRepo, never()).save(any());
    }

    @Test
    @DisplayName("多图合计超过 20MB 被拒绝")
    void 多图合计超限() {
        when(regionRepo.findById(1L)).thenReturn(Optional.of(region(1L, 1L)));
        MultipartFile a = mock(MultipartFile.class);
        when(a.isEmpty()).thenReturn(false);
        when(a.getOriginalFilename()).thenReturn("a.png");
        when(a.getSize()).thenReturn(12L * 1024 * 1024);
        MultipartFile b = mock(MultipartFile.class);
        when(b.isEmpty()).thenReturn(false);
        when(b.getOriginalFilename()).thenReturn("b.png");
        when(b.getSize()).thenReturn(9L * 1024 * 1024);

        assertThatThrownBy(() -> service.uploadVariable(1L, "directory_pdf", null,
            new MultipartFile[]{a, b}, "admin"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("20MB");
    }

    @Test
    @DisplayName("空文件被过滤后拒绝")
    void 空文件过滤后拒绝() {
        when(regionRepo.findById(1L)).thenReturn(Optional.of(region(1L, 1L)));
        MultipartFile empty = new MockMultipartFile("file", "x.png", "image/png", new byte[0]);
        MultipartFile empty2 = new MockMultipartFile("file", "y.pdf", "application/pdf", new byte[0]);

        assertThatThrownBy(() -> service.uploadVariable(1L, "directory_pdf", null,
            new MultipartFile[]{empty, empty2}, "admin"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("选择");
    }

    @Test
    @DisplayName("findEnabled 无城市/区县时返回空")
    void findEnabled空参数返回空() {
        assertThat(service.findEnabled(null, "城关区")).isEmpty();
        assertThat(service.findEnabled("兰州市", " ")).isEmpty();
    }

    @Test
    @DisplayName("不存在的配置抛异常")
    void 不存在配置抛异常() {
        when(regionRepo.findById(9L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.get(9L))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("不存在");
    }

    @Test
    @DisplayName("无变量的配置解析为空 Map")
    void 无变量解析为空() {
        DocRegionConfig config = DocRegionConfig.builder().id(1L).variables(null).build();
        assertThat(service.parseVariables(config)).isEmpty();
    }

    @Test
    @DisplayName("按年级上传写入 grades 映射并保留其它年级")
    void 按年级上传保留其它年级() {
        DocTemplate t = DocTemplate.builder().id(2L).name("按年级").title("标题")
            .schemaJson(BY_GRADE_SCHEMA).build();
        when(templateRepo.findById(2L)).thenReturn(Optional.of(t));
        DocRegionConfig existing = DocRegionConfig.builder()
            .id(2L).regionCity("兰州市").regionDistrict("城关区").templateId(2L).enabled(true)
            .variables("{\"directory_pdf\":{\"grades\":{\"二年级\":{\"url\":\"https://oss/g2.pdf\",\"key\":\"k2\"}}}}")
            .build();
        when(regionRepo.findById(2L)).thenReturn(Optional.of(existing));
        when(schoolSelectionService.listGradesForRegion("兰州市", "城关区"))
            .thenReturn(List.of("一年级", "二年级"));
        when(storageService.storeCatalog(any()))
            .thenReturn(new FileStorageService.StoredFile("https://oss/g1.pdf", "k1"));

        DocRegionConfig saved = service.uploadVariable(2L, "directory_pdf", "一年级",
            new MultipartFile[]{pdf("一年级.pdf")}, "admin");

        @SuppressWarnings("unchecked")
        Map<String, Object> var = (Map<String, Object>) service.parseVariables(saved).get("directory_pdf");
        @SuppressWarnings("unchecked")
        Map<String, Object> grades = (Map<String, Object>) var.get("grades");
        assertThat(grades).containsKeys("一年级", "二年级");
        @SuppressWarnings("unchecked")
        Map<String, Object> first = (Map<String, Object>) grades.get("一年级");
        assertThat(first).containsEntry("url", "https://oss/g1.pdf");
    }

    @Test
    @DisplayName("非候选年级被拒绝；已存但非候选的年级允许替换")
    void 年级校验() {
        DocTemplate t = DocTemplate.builder().id(2L).name("按年级").title("标题")
            .schemaJson(BY_GRADE_SCHEMA).build();
        when(templateRepo.findById(2L)).thenReturn(Optional.of(t));
        DocRegionConfig existing = DocRegionConfig.builder()
            .id(2L).regionCity("兰州市").regionDistrict("城关区").templateId(2L).enabled(true)
            .variables("{\"directory_pdf\":{\"grades\":{\"三年级\":{\"url\":\"https://oss/g3.pdf\",\"key\":\"k3\"}}}}")
            .build();
        when(regionRepo.findById(2L)).thenReturn(Optional.of(existing));
        when(schoolSelectionService.listGradesForRegion("兰州市", "城关区"))
            .thenReturn(List.of("一年级", "二年级"));
        when(storageService.storeCatalog(any()))
            .thenReturn(new FileStorageService.StoredFile("https://oss/x.pdf", "kx"));

        MultipartFile docPdf = pdf("x.pdf");
        assertThatThrownBy(() -> service.uploadVariable(2L, "directory_pdf", "九年级",
            new MultipartFile[]{docPdf}, "admin"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("年级");

        assertThatCode(() -> service.uploadVariable(2L, "directory_pdf", "三年级",
            new MultipartFile[]{docPdf}, "admin"))
            .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("按年级上传缺年级参数被拒绝")
    void 按年级缺年级被拒() {
        DocTemplate t = DocTemplate.builder().id(2L).name("按年级").title("标题")
            .schemaJson(BY_GRADE_SCHEMA).build();
        when(templateRepo.findById(2L)).thenReturn(Optional.of(t));
        when(regionRepo.findById(2L)).thenReturn(Optional.of(DocRegionConfig.builder()
            .id(2L).regionCity("兰州市").regionDistrict("城关区").templateId(2L).enabled(true).build()));

        assertThatThrownBy(() -> service.uploadVariable(2L, "directory_pdf", null,
            new MultipartFile[]{pdf("x.pdf")}, "admin"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("年级");
    }
}
