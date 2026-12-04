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

import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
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
    @Mock private OperationLogService operationLogService;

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

    @BeforeEach
    void setUp() {
        service = new DocRegionConfigService(regionRepo, templateRepo,
            new DocSchemaParser(objectMapper), storageService, operationLogService, objectMapper);
        lenient().when(templateRepo.findById(1L)).thenReturn(Optional.of(template(1L)));
        lenient().when(regionRepo.save(any(DocRegionConfig.class)))
            .thenAnswer(inv -> inv.getArgument(0));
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
            new DocRegionConfigService.SaveForm("兰州市", "城关区", 1L, true,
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
            new DocRegionConfigService.SaveForm("兰州市", "城关区", 1L, true, Map.of()), "admin"))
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
            "兰州市", "城关区", 1L, true,
            Map.of("policy_text", "政策A", "bureau_supervision_phone", "0931-1234567",
                "directory_pdf", "不是文本", "unknown", "忽略")), "admin");

        Map<String, Object> vars = service.parseVariables(saved);
        assertThat(vars).containsEntry("policy_text", "政策A")
            .containsEntry("bureau_supervision_phone", "0931-1234567")
            .doesNotContainKeys("directory_pdf", "unknown");
        verify(operationLogService).log(eq("admin"), eq("create"), eq("doc_region"), anyString(), anyString());
    }

    @Test
    @DisplayName("上传目录 PDF 写入 {url,key}，旧变量保留")
    void 上传目录PDF写入url与key() {
        DocRegionConfig existing = DocRegionConfig.builder()
            .id(1L).regionCity("兰州市").regionDistrict("城关区").templateId(1L).enabled(true)
            .variables("{\"policy_text\":\"政策A\"}")
            .build();
        when(regionRepo.findById(1L)).thenReturn(Optional.of(existing));
        when(storageService.storeCatalog(any()))
            .thenReturn(new FileStorageService.StoredFile("https://oss/cat.pdf", "doc-catalogs/cat.pdf"));
        MockMultipartFile file = new MockMultipartFile(
            "file", "目录.PDF", "application/pdf", new byte[]{1, 2, 3});

        DocRegionConfig saved = service.uploadVariable(1L, "directory_pdf", file, "admin");

        Map<String, Object> vars = service.parseVariables(saved);
        assertThat(vars).containsEntry("policy_text", "政策A");
        @SuppressWarnings("unchecked")
        Map<String, Object> fileVar = (Map<String, Object>) vars.get("directory_pdf");
        assertThat(fileVar).containsEntry("url", "https://oss/cat.pdf")
            .containsEntry("key", "doc-catalogs/cat.pdf");
    }

    @Test
    @DisplayName("上传非 PDF 或未声明的变量被拒绝")
    void 上传非法文件被拒绝() {
        DocRegionConfig existing = DocRegionConfig.builder()
            .id(1L).regionCity("兰州市").regionDistrict("城关区").templateId(1L).enabled(true).build();
        when(regionRepo.findById(1L)).thenReturn(Optional.of(existing));

        MockMultipartFile png = new MockMultipartFile(
            "file", "目录.png", "image/png", new byte[]{1});
        assertThatThrownBy(() -> service.uploadVariable(1L, "directory_pdf", png, "admin"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("PDF");

        MockMultipartFile pdf = new MockMultipartFile(
            "file", "目录.pdf", "application/pdf", new byte[]{1});
        assertThatThrownBy(() -> service.uploadVariable(1L, "policy_text", pdf, "admin"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("文件");

        verify(storageService, never()).storeCatalog(any());
    }

    @Test
    @DisplayName("目录 PDF 恰好 20MB 时允许上传")
    void 目录PDF刚好20MB允许() {
        DocRegionConfig existing = DocRegionConfig.builder()
            .id(1L).regionCity("兰州市").regionDistrict("城关区").templateId(1L).enabled(true).build();
        when(regionRepo.findById(1L)).thenReturn(Optional.of(existing));
        when(storageService.storeCatalog(any()))
            .thenReturn(new FileStorageService.StoredFile("https://oss/cat.pdf", "doc-catalogs/cat.pdf"));
        MultipartFile file = mock(MultipartFile.class);
        when(file.isEmpty()).thenReturn(false);
        when(file.getOriginalFilename()).thenReturn("目录.pdf");
        when(file.getSize()).thenReturn(DocRegionConfigService.MAX_CATALOG_BYTES);

        DocRegionConfig saved = service.uploadVariable(1L, "directory_pdf", file, "admin");

        assertThat(service.parseVariables(saved)).containsKey("directory_pdf");
        verify(storageService).storeCatalog(file);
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

        assertThatThrownBy(() -> service.uploadVariable(1L, "directory_pdf", file, "admin"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("20MB");

        verify(storageService, never()).storeCatalog(any());
        verify(regionRepo, never()).save(any());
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
}
