package com.bookstore.qrcode.integration;

import com.bookstore.qrcode.dto.DocStatsFilter;
import com.bookstore.qrcode.dto.DocSubmitRequest;
import com.bookstore.qrcode.entity.Customer;
import com.bookstore.qrcode.entity.DocSubmission;
import com.bookstore.qrcode.entity.DocTemplate;
import com.bookstore.qrcode.entity.QrCode;
import com.bookstore.qrcode.repository.CustomerRepository;
import com.bookstore.qrcode.repository.DocRegionConfigRepository;
import com.bookstore.qrcode.repository.DocSubmissionRepository;
import com.bookstore.qrcode.repository.DocTemplateRepository;
import com.bookstore.qrcode.repository.QrCodeRepository;
import com.bookstore.qrcode.service.DocDocumentStorageService;
import com.bookstore.qrcode.service.DocLinkSigner;
import com.bookstore.qrcode.service.DocRegionConfigService;
import com.bookstore.qrcode.service.DocStatsService;
import com.bookstore.qrcode.service.DocSubmissionService;
import com.bookstore.qrcode.service.DocTemplateService;
import com.bookstore.qrcode.service.FileStorageService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.mock.mockito.MockBean;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.when;

/**
 * 地区文书表单端到端集成测试：首期模板落库 → 学校活码提交 → 去重 → 统计 → 作废 → 重新签署。
 *
 * <p>使用真实 {@code DocTemplateService}/{@code DocRegionConfigService}/{@code DocSubmissionService}/
 * {@code DocStatsService} 与 H2 数据库，仅把 {@link DocDocumentStorageService} 替换为 Mock，
 * 以假 OSS 键绕开真实对象存储依赖。</p>
 *
 * @author Bookstore Dev
 * @since 2026-12-04
 */
@DisplayName("文书表单—端到端流程")
class DocFormFlowTest extends BaseIntegrationTest {

    private static final String CITY = "文书测试市";
    private static final String DISTRICT = "文书测试区";
    private static final String SCHOOL_ID = "SCH-DOC-FLOW-001";
    private static final String SCHOOL_NAME = "文书流程测试学校";
    private static final String GRADE = "三年级";
    private static final String CLASS_NAME = "2班";

    /** 1×1 透明 PNG，满足服务端 PNG 魔数校验。 */
    private static final String SIGNATURE_DATA_URL = "data:image/png;base64,"
        + "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==";

    private static final String SIGNED_PREFIX = "/doc/signed/";

    @MockBean private DocDocumentStorageService storage;

    @Autowired private DocTemplateService templateService;
    @Autowired private DocRegionConfigService regionService;
    @Autowired private DocSubmissionService submissionService;
    @Autowired private DocStatsService statsService;
    @Autowired private DocLinkSigner linkSigner;
    @Autowired private DocSubmissionRepository submissionRepo;
    @Autowired private DocTemplateRepository templateRepo;
    @Autowired private DocRegionConfigRepository regionRepo;
    @Autowired private QrCodeRepository qrCodeRepo;
    @Autowired private CustomerRepository customerRepo;

    private DocSubmissionService.DocSubmitResult first;

    @BeforeEach
    void setUp() throws Exception {
        submissionRepo.deleteAll();
        regionRepo.deleteAll();
        templateRepo.deleteAll();
        customerRepo.deleteAll();
        qrCodeRepo.deleteAll();

        when(storage.storeSignature(any(byte[].class)))
            .thenReturn(new FileStorageService.StoredFile(
                "https://fake-oss/doc-signatures/fake.png", "doc-signatures/fake.png"));
        when(storage.storePdf(any(byte[].class)))
            .thenReturn(new FileStorageService.StoredFile(
                "https://fake-oss/doc-pdfs/fake.pdf", "doc-pdfs/fake.pdf"));
        doNothing().when(storage).deleteByKey(any());
    }

    @Test
    @DisplayName("学校活码提交 → 重复拒绝 → 统计 → 作废 → 重新签署")
    void 学校活码提交后统计作废再签署() throws Exception {
        // 1. 首期模板（docs/doc-templates/意向确认单.json）+ 地区配置 + 学校级活码 + 客户
        String schemaJson = Files.readString(
            Path.of("docs", "doc-templates", "意向确认单.json"), StandardCharsets.UTF_8);
        DocTemplate template = templateService.create(
            "意向确认单", null, "学生家长自愿购买教辅材料确认书", null, null, null, null,
            schemaJson, "甘肃省新华书店有限责任公司", "tester");

        Map<String, String> textVars = new LinkedHashMap<>();
        textVars.put("policy_text", "根据教育部门有关规定，教辅材料由家长自愿申请学校代购。");
        textVars.put("bureau_supervision_phone", "0931-1111111");
        regionService.create(new DocRegionConfigService.SaveForm(
            CITY, DISTRICT, template.getId(), true, null, textVars), "tester");

        QrCode qr = qrCodeRepo.save(QrCode.builder()
            .schoolName(SCHOOL_NAME)
            .schoolId(SCHOOL_ID)
            .regionCity(CITY)
            .regionDistrict(DISTRICT)
            .build());
        Customer customer = customerRepo.save(Customer.builder()
            .externalUserid("wm-doc-flow-001")
            .name("流程家长")
            .status(Customer.CustomerStatus.active)
            .currentAgent("agent-doc-flow")
            .addedAgent("agent-doc-flow")
            .build());
        String sig = linkSigner.sign(qr.getId(), customer.getId());

        // 2. 首次提交成功，返回成稿令牌，签字图与 PDF 均已回填
        first = submissionService.submit(request(qr, customer, sig, "王小明"));
        assertThat(first.success()).isTrue();
        assertThat(first.documentUrl()).startsWith(SIGNED_PREFIX);
        String token1 = tokenOf(first);

        DocSubmission saved = submissionRepo.findByViewToken(token1).orElseThrow();
        assertThat(saved.getPdfKey()).isNotNull();
        assertThat(saved.getSignatureKey()).isNotNull();
        assertThat(saved.getVoided()).isFalse();
        assertThat(saved.getSchoolName()).isEqualTo(SCHOOL_NAME);

        // 3. 同客户同学生再次提交 → 已签署
        DocSubmissionService.DocSubmitResult duplicate =
            submissionService.submit(request(qr, customer, sig, "王小明"));
        assertThat(duplicate.success()).isFalse();
        assertThat(duplicate.error()).isEqualTo("该学生已签署");

        // 4. 按市/区/学校汇总 → 有效 1 份，去重家长 1 人
        DocStatsFilter filter = new DocStatsFilter(CITY, DISTRICT, SCHOOL_NAME, GRADE, CLASS_NAME,
            null, null);
        List<DocStatsService.SummaryRow> rows = statsService.summary(filter);
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).count()).isEqualTo(1);
        assertThat(rows.get(0).distinctCustomers()).isEqualTo(1);

        // 5. 作废 → 汇总归零，旧提交 voided=true 且去重键清空
        statsService.voidSubmission(saved.getId(), "测试作废", "tester");
        assertThat(statsService.summary(filter)).isEmpty();
        DocSubmission voided = submissionRepo.findById(saved.getId()).orElseThrow();
        assertThat(voided.getVoided()).isTrue();
        assertThat(voided.getDedupKey()).isNull();

        // 6. 同学生重新签署成功，令牌不同，统计恢复为 1
        DocSubmissionService.DocSubmitResult again =
            submissionService.submit(request(qr, customer, sig, "王小明"));
        assertThat(again.success()).isTrue();
        assertThat(again.documentUrl()).startsWith(SIGNED_PREFIX);
        assertThat(tokenOf(again)).isNotEqualTo(token1);

        List<DocStatsService.SummaryRow> rowsAfter = statsService.summary(filter);
        assertThat(rowsAfter).hasSize(1);
        assertThat(rowsAfter.get(0).count()).isEqualTo(1);
        assertThat(rowsAfter.get(0).distinctCustomers()).isEqualTo(1);
    }

    /** 构造一次学校级活码的提交；consent 块位于第 4 节第 3 块，键为 {@code consent:3:2}。 */
    private DocSubmitRequest request(QrCode qr, Customer customer, String sig, String studentName) {
        Map<String, Object> fieldData = new LinkedHashMap<>();
        fieldData.put("school", SCHOOL_NAME);
        fieldData.put("grade", GRADE);
        fieldData.put("class", CLASS_NAME);
        fieldData.put("studentName", studentName);
        fieldData.put("parentName", "王家长");
        fieldData.put("relation", "父亲");
        fieldData.put("phone", "13800138000");
        Map<String, Boolean> consent = Map.of("consent:3:2", true);
        return new DocSubmitRequest(qr.getId(), customer.getId(), sig, null, null,
            fieldData, SIGNATURE_DATA_URL, consent);
    }

    private static String tokenOf(DocSubmissionService.DocSubmitResult result) {
        return result.documentUrl().substring(SIGNED_PREFIX.length());
    }
}
