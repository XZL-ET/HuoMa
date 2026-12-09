package com.bookstore.qrcode.service;

import com.bookstore.qrcode.config.RedisConfig;
import com.bookstore.qrcode.dto.DocSubmitRequest;
import com.bookstore.qrcode.entity.Customer;
import com.bookstore.qrcode.entity.DocRegionConfig;
import com.bookstore.qrcode.entity.DocSubmission;
import com.bookstore.qrcode.entity.DocTemplate;
import com.bookstore.qrcode.entity.QrCode;
import com.bookstore.qrcode.entity.QrCodeGroup;
import com.bookstore.qrcode.entity.School;
import com.bookstore.qrcode.repository.CustomerRepository;
import com.bookstore.qrcode.repository.DocSubmissionRepository;
import com.bookstore.qrcode.repository.DocTemplateRepository;
import com.bookstore.qrcode.repository.QrCodeGroupRepository;
import com.bookstore.qrcode.repository.QrCodeRepository;
import com.bookstore.qrcode.repository.SchoolRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.redis.core.StreamOperations;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link DocSubmissionService} 单元测试：校验、学校解析、去重、OSS 存档失败清理、县区码转接与打标事件。
 *
 * <p>使用真实的 schema 解析器 / 链接签名器 / 姓名规范化，其余数据库、OSS、PDF、Redis 均为 mock。</p>
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class DocSubmissionServiceTest {

    private static final Long QR_ID = 3L;
    private static final Long CUSTOMER_ID = 2L;
    private static final Long TEMPLATE_ID = 7L;

    private static final String SCHEMA_JSON = """
        {"sections":[
          {"title":"一、学生信息","blocks":[
            {"type":"field","name":"studentName","label":"学生姓名","input":"text","required":true},
            {"type":"field","name":"phone","label":"家长手机","input":"phone","required":true},
            {"type":"field","name":"grade","label":"年级","input":"standard","required":true},
            {"type":"field","name":"class","label":"班级","input":"standard","required":true}
          ]},
          {"title":"二、确认","blocks":[
            {"type":"consent","text":"我已阅读并同意上述政策说明","required":true},
            {"type":"signature","label":"家长确认签字","required":true},
            {"type":"date","label":"签字日期"}
          ]}
        ]}
        """;

    private static final String VALIDATION_SCHEMA_JSON = """
        {"sections":[
          {"title":"综合信息","blocks":[
            {"type":"field","name":"studentName","label":"学生姓名","input":"text","required":true},
            {"type":"field","name":"relation","label":"关系","input":"select","required":true,"options":["父亲","母亲"]},
            {"type":"field","name":"hobbies","label":"爱好","input":"multiselect","options":["阅读","运动"]},
            {"type":"field","name":"phone","label":"家长手机","input":"phone","required":true},
            {"type":"consent","text":"同意条款","required":true},
            {"type":"signature","label":"签字","required":true},
            {"type":"date","label":"日期","mode":"input","required":true}
          ]}
        ]}
        """;

    private static final byte[] PNG_BYTES = {
        (byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x00, 0x00, 0x00
    };
    private static final String PNG_DATA_URL =
        "data:image/png;base64," + Base64.getEncoder().encodeToString(PNG_BYTES);

    @Mock private DocSubmissionRepository repo;
    @Mock private QrCodeRepository qrCodeRepo;
    @Mock private CustomerRepository customerRepo;
    @Mock private SchoolRepository schoolRepo;
    @Mock private QrCodeGroupRepository groupRepo;
    @Mock private DocRegionConfigService regionService;
    @Mock private DocTemplateRepository templateRepo;
    @Mock private DocDocumentStorageService storage;
    @Mock private DocPdfService pdf;
    @Mock private AlertService alertService;
    @Mock private SchoolSelectionService schoolSelectionService;
    @Mock private SchoolSupervisionPhoneService phoneService;
    @Mock private StringRedisTemplate redisTemplate;
    @Mock private StreamOperations<String, Object, Object> streamOps;

    private DocSubmissionService service;
    private DocPdfGenerationService generationService;
    private DocLinkSigner signer;
    private QrCode qr;
    private DocTemplate template;
    private DocRegionConfig config;
    private Customer customer;

    @BeforeEach
    void setUp() {
        signer = new DocLinkSigner("unit-test-secret");
        generationService = new DocPdfGenerationService(repo, storage, pdf, new ObjectMapper());
        service = new DocSubmissionService(
            repo, qrCodeRepo, customerRepo, schoolRepo, groupRepo, regionService, templateRepo,
            new DocSchemaParser(new ObjectMapper()), signer, storage, generationService, alertService,
            schoolSelectionService, phoneService, redisTemplate, new ObjectMapper());
        // 默认按同步模式（等同 DOC_PDF_ASYNC_ENABLED=false），逐用例按需打开异步
        org.springframework.test.util.ReflectionTestUtils.setField(service, "pdfAsyncEnabled", false);

        qr = QrCode.builder()
            .id(QR_ID).schoolId("SCH-000").schoolName("活码学校")
            .regionCity("兰州市").regionDistrict("城关区").build();
        template = DocTemplate.builder()
            .id(TEMPLATE_ID).name("意向单").title("确认书").footerText("落款")
            .schemaJson(SCHEMA_JSON).build();
        config = DocRegionConfig.builder()
            .id(1L).regionCity("兰州市").regionDistrict("城关区")
            .templateId(TEMPLATE_ID).enabled(true).variables("{}").build();
        customer = Customer.builder()
            .id(CUSTOMER_ID).externalUserid("ext-1").currentAgent("agent-1").build();

        when(qrCodeRepo.findById(QR_ID)).thenReturn(Optional.of(qr));
        when(regionService.findEnabled("兰州市", "城关区")).thenReturn(Optional.of(config));
        when(regionService.parseVariables(any())).thenReturn(new LinkedHashMap<>());
        when(templateRepo.findById(TEMPLATE_ID)).thenReturn(Optional.of(template));
        when(repo.existsByDedupKey(anyString())).thenReturn(false);
        when(repo.saveAndFlush(any())).thenAnswer(inv -> {
            DocSubmission saved = inv.getArgument(0);
            saved.setId(100L);
            return saved;
        });
        when(repo.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(storage.storeSignature(any(byte[].class)))
            .thenReturn(new FileStorageService.StoredFile("https://oss/sig.png", "doc-signatures/sig.png"));
        when(storage.storePdf(any(byte[].class)))
            .thenReturn(new FileStorageService.StoredFile("https://oss/doc.pdf", "doc-pdfs/doc.pdf"));
        when(pdf.render(any())).thenReturn(new byte[]{1, 2, 3});
        when(phoneService.findPhone(any())).thenReturn(Optional.empty());
        when(customerRepo.findById(CUSTOMER_ID)).thenReturn(Optional.of(customer));
        when(redisTemplate.opsForStream()).thenReturn(streamOps);
        when(schoolSelectionService.isCountyCode(any())).thenReturn(false);
    }

    // ==================== 主流程 ====================

    @Test
    void 合法提交落库并返回成稿URL() {
        DocSubmissionService.DocSubmitResult result = service.submit(baseRequest("张三"));

        assertThat(result.success()).isTrue();
        assertThat(result.documentUrl()).startsWith("/doc/signed/");

        ArgumentCaptor<DocSubmission> captor = ArgumentCaptor.forClass(DocSubmission.class);
        verify(repo).saveAndFlush(captor.capture());
        DocSubmission saved = captor.getValue();
        assertThat(saved.getStudentNameNorm()).isEqualTo("张三");
        assertThat(saved.getDedupKey()).isEqualTo("2:3:张三");
        assertThat(saved.getSchoolId()).isEqualTo("SCH-000");
        assertThat(saved.getSchoolName()).isEqualTo("活码学校");
        assertThat(saved.getGrade()).isEqualTo("七年级");
        assertThat(saved.getClassName()).isEqualTo("一班");
        assertThat(saved.getRegionCity()).isEqualTo("兰州市");
        assertThat(saved.getRegionDistrict()).isEqualTo("城关区");
        assertThat(saved.getViewToken()).hasSizeGreaterThanOrEqualTo(40);
        assertThat(saved.getTemplateSnapshot()).contains("确认书");
        assertThat(saved.getFieldData()).contains("张三").contains("七年级");
        assertThat(saved.getConsentTextSnapshot()).contains("我已阅读并同意");
        // 回填签字与 PDF
        assertThat(saved.getSignatureUrl()).isEqualTo("https://oss/sig.png");
        assertThat(saved.getSignatureKey()).isEqualTo("doc-signatures/sig.png");
        assertThat(saved.getPdfUrl()).isEqualTo("https://oss/doc.pdf");
        assertThat(saved.getPdfKey()).isEqualTo("doc-pdfs/doc.pdf");
        verify(repo, atLeastOnce()).save(saved);
    }

    @Test
    @DisplayName("异步模式提交只入队、不渲染 PDF")
    void 异步模式提交只入队不渲染() {
        org.springframework.test.util.ReflectionTestUtils.setField(service, "pdfAsyncEnabled", true);

        DocSubmissionService.DocSubmitResult result = service.submit(baseRequest("张三"));

        assertThat(result.success()).isTrue();
        ArgumentCaptor<DocSubmission> captor = ArgumentCaptor.forClass(DocSubmission.class);
        verify(repo).saveAndFlush(captor.capture());
        DocSubmission saved = captor.getValue();
        assertThat(saved.getSignatureUrl()).isEqualTo("https://oss/sig.png");
        assertThat(saved.getSignatureKey()).isEqualTo("doc-signatures/sig.png");
        assertThat(saved.getPdfKey()).isNull();
        verify(streamOps).add(eq(RedisConfig.DOCPDF_STREAM_KEY),
            eq(Map.of("submission_id", "100")));
        verify(pdf, never()).render(any());
    }

    @Test
    @DisplayName("入队失败时回退同步生成，提交仍成功")
    void 入队失败回退同步生成() {
        org.springframework.test.util.ReflectionTestUtils.setField(service, "pdfAsyncEnabled", true);
        when(streamOps.add(eq(RedisConfig.DOCPDF_STREAM_KEY), anyMap()))
            .thenThrow(new RuntimeException("redis down"));

        DocSubmissionService.DocSubmitResult result = service.submit(baseRequest("张三"));

        assertThat(result.success()).isTrue();
        ArgumentCaptor<DocSubmission> captor = ArgumentCaptor.forClass(DocSubmission.class);
        verify(repo).saveAndFlush(captor.capture());
        assertThat(captor.getValue().getPdfKey()).isEqualTo("doc-pdfs/doc.pdf");
        verify(pdf).render(any());
    }

    @Test
    void 签名不合法直接拒绝() {
        DocSubmitRequest req = new DocSubmitRequest(QR_ID, CUSTOMER_ID, "bad-signature",
            null, null, baseFieldData("张三"), PNG_DATA_URL, baseConsent());

        assertThat(service.submit(req).error()).isEqualTo("签名无效");
        verify(repo, never()).saveAndFlush(any());
    }

    @Test
    void 同学生重复提交提示已签署() {
        when(repo.existsByDedupKey("2:3:张三")).thenReturn(true);

        assertThat(service.submit(baseRequest("张三")).error()).isEqualTo("该学生已签署");
        verify(repo, never()).saveAndFlush(any());
    }

    @Test
    void 同一家长不同学生可各签一份() {
        when(repo.existsByDedupKey("2:3:张三")).thenReturn(false);
        when(repo.existsByDedupKey("2:3:李四")).thenReturn(false);

        assertThat(service.submit(baseRequest("张三")).success()).isTrue();
        assertThat(service.submit(baseRequest("李四")).success()).isTrue();
    }

    @Test
    void 唯一索引冲突也提示已签署() {
        doThrow(new DataIntegrityViolationException("uk_doc_dedup")).when(repo).saveAndFlush(any());

        assertThat(service.submit(baseRequest("张三")).error()).isEqualTo("该学生已签署");
    }

    @Test
    void 去重唯一键冲突才提示已签署() {
        doThrow(new DataIntegrityViolationException(
            "could not execute statement; constraint uk_doc_dedup"))
            .when(repo).saveAndFlush(any());

        assertThat(service.submit(baseRequest("张三")).error()).isEqualTo("该学生已签署");
    }

    @Test
    void 非去重的数据完整性冲突按存档失败处理() {
        doThrow(new DataIntegrityViolationException(
            "Data truncation: Data too long for column 'school_name'"))
            .when(repo).saveAndFlush(any());

        DocSubmissionService.DocSubmitResult result = service.submit(baseRequest("张三"));

        assertThat(result.success()).isFalse();
        assertThat(result.error()).isEqualTo("文书存档失败，请重试");
        // 非去重冲突不应误删占位行（占位尚未成功写入）
        verify(repo, never()).delete(any());
    }

    @Test
    void PDF生成失败删除占位行与已存签字并返回可重试() {
        when(pdf.render(any())).thenThrow(new RuntimeException("boom"));

        DocSubmissionService.DocSubmitResult result = service.submit(baseRequest("张三"));

        assertThat(result.success()).isFalse();
        assertThat(result.error()).contains("请重试");
        verify(repo).delete(any());
        verify(storage).deleteByKey(startsWith("doc-signatures/"));
    }

    // ==================== 学校维度不可伪造 ====================

    @Test
    void 学校级活码忽略请求里的学校覆盖() {
        DocSubmitRequest req = new DocSubmitRequest(QR_ID, CUSTOMER_ID, sig(),
            "fake-id", "伪造学校", baseFieldData("张三"), PNG_DATA_URL, baseConsent());

        assertThat(service.submit(req).success()).isTrue();

        ArgumentCaptor<DocSubmission> captor = ArgumentCaptor.forClass(DocSubmission.class);
        verify(repo).saveAndFlush(captor.capture());
        assertThat(captor.getValue().getSchoolName()).isEqualTo("活码学校");
        assertThat(captor.getValue().getSchoolId()).isEqualTo("SCH-000");
    }

    @Test
    @DisplayName("学校级活码允许再签选择本地区其他学校")
    @SuppressWarnings("unchecked")
    void 学校级活码允许选择本地区其他学校() {
        when(schoolRepo.findBySchoolIdAndDeletedFalse("SCH-001"))
            .thenReturn(Optional.of(countySchool()));
        when(phoneService.findPhone("SCH-001")).thenReturn(Optional.of("0931-2223333"));

        DocSubmitRequest req = new DocSubmitRequest(QR_ID, CUSTOMER_ID, sig(),
            "SCH-001", "任意提交名", baseFieldData("张三"), PNG_DATA_URL, baseConsent());

        assertThat(service.submit(req).success()).isTrue();

        ArgumentCaptor<DocSubmission> captor = ArgumentCaptor.forClass(DocSubmission.class);
        verify(repo).saveAndFlush(captor.capture());
        assertThat(captor.getValue().getSchoolId()).isEqualTo("SCH-001");
        assertThat(captor.getValue().getSchoolName()).isEqualTo("真实第一中学");

        ArgumentCaptor<DocPdfService.DocPdfContext> pdfCaptor =
            ArgumentCaptor.forClass(DocPdfService.DocPdfContext.class);
        verify(pdf).render(pdfCaptor.capture());
        assertThat(pdfCaptor.getValue().schoolPhone()).isEqualTo("0931-2223333");

        // 所选学校须进入打标事件，供「学校-市州」标签回写
        ArgumentCaptor<Map> eventCaptor = ArgumentCaptor.forClass(Map.class);
        verify(streamOps).add(eq(RedisConfig.TAG_STREAM_KEY), eventCaptor.capture());
        assertThat(String.valueOf(eventCaptor.getValue().get("event")))
            .contains("\"school_name\":\"真实第一中学\"");
    }

    @Test
    @DisplayName("学校级活码选择外地区学校被拒绝")
    void 学校级活码选择外地区学校被拒绝() {
        School other = School.builder().id(2L).schoolId("SCH-002").schoolName("外区学校")
            .regionCity("兰州市").regionDistrict("七里河区").build();
        when(schoolRepo.findBySchoolIdAndDeletedFalse("SCH-002")).thenReturn(Optional.of(other));

        DocSubmitRequest req = new DocSubmitRequest(QR_ID, CUSTOMER_ID, sig(),
            "SCH-002", null, baseFieldData("张三"), PNG_DATA_URL, baseConsent());

        assertThat(service.submit(req).error()).contains("地区");
        verify(repo, never()).saveAndFlush(any());
    }

    @Test
    void 县区码按schoolId解析真实学校名() {
        useCountyCode();
        when(schoolRepo.findBySchoolIdAndDeletedFalse("SCH-001"))
            .thenReturn(Optional.of(countySchool()));

        DocSubmitRequest req = new DocSubmitRequest(QR_ID, CUSTOMER_ID, sig(),
            "SCH-001", "伪造学校名", baseFieldData("张三"), PNG_DATA_URL, baseConsent());

        assertThat(service.submit(req).success()).isTrue();

        ArgumentCaptor<DocSubmission> captor = ArgumentCaptor.forClass(DocSubmission.class);
        verify(repo).saveAndFlush(captor.capture());
        assertThat(captor.getValue().getSchoolId()).isEqualTo("SCH-001");
        assertThat(captor.getValue().getSchoolName()).isEqualTo("真实第一中学");
    }

    @Test
    void 县区码学校不属于当前地区被拒绝() {
        useCountyCode();
        School other = School.builder().id(2L).schoolId("SCH-002").schoolName("外区学校")
            .regionCity("兰州市").regionDistrict("七里河区").build();
        when(schoolRepo.findBySchoolIdAndDeletedFalse("SCH-002")).thenReturn(Optional.of(other));

        DocSubmitRequest req = new DocSubmitRequest(QR_ID, CUSTOMER_ID, sig(),
            "SCH-002", null, baseFieldData("张三"), PNG_DATA_URL, baseConsent());

        assertThat(service.submit(req).error()).contains("地区");
        verify(repo, never()).saveAndFlush(any());
    }

    @Test
    void 联盟码学校必须在schoolList内() {
        QrCode allianceQr = QrCode.builder()
            .id(QR_ID).schoolId("GROUP-9").schoolName("联盟码")
            .regionCity("兰州市").regionDistrict("城关区").groupId(9L).build();
        when(qrCodeRepo.findById(QR_ID)).thenReturn(Optional.of(allianceQr));
        QrCodeGroup group = QrCodeGroup.builder().id(9L).schoolList("甲学校\n乙学校").build();
        when(groupRepo.findById(9L)).thenReturn(Optional.of(group));

        DocSubmitRequest invalid = new DocSubmitRequest(QR_ID, CUSTOMER_ID, sig(),
            null, "丙学校", baseFieldData("张三"), PNG_DATA_URL, baseConsent());
        assertThat(service.submit(invalid).error()).isEqualTo("请选择有效学校");

        DocSubmitRequest valid = new DocSubmitRequest(QR_ID, CUSTOMER_ID, sig(),
            null, "甲学校", baseFieldData("张三"), PNG_DATA_URL, baseConsent());
        assertThat(service.submit(valid).success()).isTrue();
    }

    @Test
    void 联盟码忽略请求schoolId并按学校名解析真实学校() {
        useAllianceCode();
        School real = School.builder().id(11L).schoolId("SCH-REAL").schoolName("甲学校")
            .regionCity("兰州市").regionDistrict("城关区").build();
        when(schoolRepo.findByRegionCityAndRegionDistrictAndDeletedFalseOrderBySchoolName(
            "兰州市", "城关区")).thenReturn(List.of(real));
        when(phoneService.findPhone("SCH-REAL")).thenReturn(Optional.of("0931-1234567"));

        DocSubmitRequest req = new DocSubmitRequest(QR_ID, CUSTOMER_ID, sig(),
            "SCH-FOREIGN", "甲学校", baseFieldData("张三"), PNG_DATA_URL, baseConsent());

        assertThat(service.submit(req).success()).isTrue();

        ArgumentCaptor<DocSubmission> captor = ArgumentCaptor.forClass(DocSubmission.class);
        verify(repo).saveAndFlush(captor.capture());
        assertThat(captor.getValue().getSchoolId()).isEqualTo("SCH-REAL");
        assertThat(captor.getValue().getSchoolName()).isEqualTo("甲学校");

        ArgumentCaptor<DocPdfService.DocPdfContext> pdfCaptor =
            ArgumentCaptor.forClass(DocPdfService.DocPdfContext.class);
        verify(pdf).render(pdfCaptor.capture());
        assertThat(pdfCaptor.getValue().schoolPhone()).isEqualTo("0931-1234567");

        verify(phoneService).findPhone("SCH-REAL");
        verify(phoneService, never()).findPhone("SCH-FOREIGN");
    }

    @Test
    void 联盟码学校无法在地区内解析时存null且跳过监督电话() {
        useAllianceCode();
        when(schoolRepo.findByRegionCityAndRegionDistrictAndDeletedFalseOrderBySchoolName(
            "兰州市", "城关区")).thenReturn(List.of());

        DocSubmitRequest req = new DocSubmitRequest(QR_ID, CUSTOMER_ID, sig(),
            "SCH-FOREIGN", "甲学校", baseFieldData("张三"), PNG_DATA_URL, baseConsent());

        assertThat(service.submit(req).success()).isTrue();

        ArgumentCaptor<DocSubmission> captor = ArgumentCaptor.forClass(DocSubmission.class);
        verify(repo).saveAndFlush(captor.capture());
        assertThat(captor.getValue().getSchoolId()).isNull();
        assertThat(captor.getValue().getSchoolName()).isEqualTo("甲学校");

        ArgumentCaptor<DocPdfService.DocPdfContext> pdfCaptor =
            ArgumentCaptor.forClass(DocPdfService.DocPdfContext.class);
        verify(pdf).render(pdfCaptor.capture());
        assertThat(pdfCaptor.getValue().schoolPhone()).isNull();

        verify(phoneService, never()).findPhone(any());
    }

    // ==================== 存储失败与转接 ====================

    @Test
    void OSS不可用返回可重试错误并告警() {
        when(storage.storeSignature(any(byte[].class)))
            .thenThrow(new DocStorageUnavailableException("OSS 未启用"));

        DocSubmissionService.DocSubmitResult result = service.submit(baseRequest("张三"));

        assertThat(result.success()).isFalse();
        assertThat(result.error()).contains("请重试");
        verify(repo).delete(any());
        verify(alertService).createAlert(isNull(), eq("doc_storage_failed"),
            any(), any(), any(), eq(QR_ID));
    }

    @Test
    void 县区码提交成功后发起转接并投递打标事件() {
        useCountyCode();
        when(schoolRepo.findBySchoolIdAndDeletedFalse("SCH-001"))
            .thenReturn(Optional.of(countySchool()));

        DocSubmitRequest req = new DocSubmitRequest(QR_ID, CUSTOMER_ID, sig(),
            "SCH-001", null, baseFieldData("张三"), PNG_DATA_URL, baseConsent());
        assertThat(service.submit(req).success()).isTrue();

        verify(schoolSelectionService).initiateCountyTransfer(
            eq(CUSTOMER_ID), eq("agent-1"), eq("ext-1"), eq("SCH-001"), eq("真实第一中学"));
        verify(redisTemplate).opsForStream();
        verify(streamOps).add(eq(RedisConfig.TAG_STREAM_KEY), anyMap());
    }

    @Test
    void 无currentAgent时转接回退addedAgent() {
        useCountyCode();
        when(schoolRepo.findBySchoolIdAndDeletedFalse("SCH-001"))
            .thenReturn(Optional.of(countySchool()));
        when(customerRepo.findById(CUSTOMER_ID)).thenReturn(Optional.of(
            Customer.builder().id(CUSTOMER_ID).externalUserid("ext-1").addedAgent("added-9").build()));

        DocSubmitRequest req = new DocSubmitRequest(QR_ID, CUSTOMER_ID, sig(),
            "SCH-001", null, baseFieldData("张三"), PNG_DATA_URL, baseConsent());
        assertThat(service.submit(req).success()).isTrue();

        verify(schoolSelectionService).initiateCountyTransfer(
            eq(CUSTOMER_ID), eq("added-9"), eq("ext-1"), eq("SCH-001"), eq("真实第一中学"));
    }

    // ==================== 结构校验 ====================

    @Test
    void 缺少必填字段被拒绝() {
        Map<String, Object> fd = baseFieldData("张三");
        fd.remove("phone");

        assertThat(service.submit(requestWith(fd)).error()).contains("家长手机");
    }

    @Test
    void 电话格式不合法被拒绝() {
        Map<String, Object> fd = baseFieldData("张三");
        fd.put("phone", "12345");

        assertThat(service.submit(requestWith(fd)).error()).contains("手机号");
    }

    @Test
    void 同意项未勾选被拒绝() {
        Map<String, Boolean> consent = baseConsent();
        consent.put("consent:1:0", false);
        DocSubmitRequest req = new DocSubmitRequest(QR_ID, CUSTOMER_ID, sig(),
            null, null, baseFieldData("张三"), PNG_DATA_URL, consent);

        assertThat(service.submit(req).error()).contains("同意");
    }

    @Test
    void 单选值必须在选项内() {
        useValidationTemplate();
        Map<String, Object> fd = validationFieldData("张三");
        fd.put("relation", "老师");

        assertThat(service.submit(validationRequest(fd)).error()).contains("关系");
    }

    @Test
    void 多选必须为数组且值在选项内() {
        useValidationTemplate();
        Map<String, Object> fd = validationFieldData("张三");
        fd.put("hobbies", "阅读"); // 非数组

        assertThat(service.submit(validationRequest(fd)).error()).contains("爱好");
    }

    @Test
    void 日期必须按yyyyMMdd解析() {
        useValidationTemplate();
        Map<String, Object> fd = validationFieldData("张三");
        fd.put("date:0:6", "2026/12/04");

        assertThat(service.submit(validationRequest(fd)).error()).contains("日期");
    }

    @Test
    void 学生姓名规范化后去空白用于去重键() {
        assertThat(service.computeDedupKey(CUSTOMER_ID, QR_ID, " 张 三　")).isEqualTo("2:3:张三");
    }

    // ==================== 辅助 ====================

    private void useCountyCode() {
        QrCode countyQr = QrCode.builder()
            .id(QR_ID).schoolId("county:兰州市:城关区").schoolName("城关区县码")
            .regionCity("兰州市").regionDistrict("城关区").build();
        when(qrCodeRepo.findById(QR_ID)).thenReturn(Optional.of(countyQr));
        when(schoolSelectionService.isCountyCode(countyQr)).thenReturn(true);
    }

    private void useAllianceCode() {
        QrCode allianceQr = QrCode.builder()
            .id(QR_ID).schoolId("GROUP-9").schoolName("联盟码")
            .regionCity("兰州市").regionDistrict("城关区").groupId(9L).build();
        when(qrCodeRepo.findById(QR_ID)).thenReturn(Optional.of(allianceQr));
        when(groupRepo.findById(9L)).thenReturn(Optional.of(
            QrCodeGroup.builder().id(9L).schoolList("甲学校\n乙学校").build()));
    }

    private School countySchool() {
        return School.builder().id(1L).schoolId("SCH-001").schoolName("真实第一中学")
            .regionCity("兰州市").regionDistrict("城关区").build();
    }

    private void useValidationTemplate() {
        DocTemplate validationTemplate = DocTemplate.builder()
            .id(TEMPLATE_ID).name("校验模板").title("校验书").schemaJson(VALIDATION_SCHEMA_JSON).build();
        when(templateRepo.findById(TEMPLATE_ID)).thenReturn(Optional.of(validationTemplate));
    }

    private String sig() {
        return signer.sign(QR_ID, CUSTOMER_ID);
    }

    private Map<String, Object> baseFieldData(String studentName) {
        Map<String, Object> fd = new LinkedHashMap<>();
        fd.put("studentName", studentName);
        fd.put("phone", "13800138000");
        fd.put("grade", "七年级");
        fd.put("class", "一班");
        return fd;
    }

    private Map<String, Boolean> baseConsent() {
        Map<String, Boolean> consent = new LinkedHashMap<>();
        consent.put("consent:1:0", true);
        return consent;
    }

    private DocSubmitRequest baseRequest(String studentName) {
        return new DocSubmitRequest(QR_ID, CUSTOMER_ID, sig(), null, null,
            baseFieldData(studentName), PNG_DATA_URL, baseConsent());
    }

    private DocSubmitRequest requestWith(Map<String, Object> fieldData) {
        return new DocSubmitRequest(QR_ID, CUSTOMER_ID, sig(), null, null,
            fieldData, PNG_DATA_URL, baseConsent());
    }

    private Map<String, Object> validationFieldData(String studentName) {
        Map<String, Object> fd = new LinkedHashMap<>();
        fd.put("studentName", studentName);
        fd.put("relation", "父亲");
        fd.put("hobbies", List.of("阅读"));
        fd.put("phone", "13800138000");
        fd.put("date:0:6", "2026-12-04");
        return fd;
    }

    private Map<String, Boolean> validationConsent() {
        Map<String, Boolean> consent = new LinkedHashMap<>();
        consent.put("consent:0:4", true);
        return consent;
    }

    private DocSubmitRequest validationRequest(Map<String, Object> fieldData) {
        return new DocSubmitRequest(QR_ID, CUSTOMER_ID, sig(), null, null,
            fieldData, PNG_DATA_URL, validationConsent());
    }
}
