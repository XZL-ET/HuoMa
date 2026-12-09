package com.bookstore.qrcode.service;

import com.bookstore.qrcode.config.RedisConfig;
import com.bookstore.qrcode.dto.DocSchema;
import com.bookstore.qrcode.dto.DocSchema.Block;
import com.bookstore.qrcode.dto.DocSchema.Section;
import com.bookstore.qrcode.dto.DocSubmitRequest;
import com.bookstore.qrcode.entity.AgentAlert;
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
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.security.SecureRandom;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * 文书提交的核心编排：签名校验 → 结构校验 → 学校解析 → 去重占位 → 签字/PDF 存 OSS → 转接与打标。
 *
 * <p><b>写入顺序（防并发与孤儿文件）：</b></p>
 * <ol>
 *   <li>校验通过后先 {@code saveAndFlush} 占位行（{@code dedup_key} 唯一索引抢先占位，PDF/签字键为空）；</li>
 *   <li>存储签字图、渲染并存储 PDF，再回填 URL/键；</li>
 *   <li>任一步失败删除占位行并尽力删除已存文件，记 {@code doc_storage_failed} 告警，返回可重试错误；</li>
 *   <li>重复请求撞唯一键直接返回「该学生已签署」。</li>
 * </ol>
 *
 * <p>本方法刻意<b>不</b>包在单个数据库事务里：占位行需在 PDF 生成前独立提交，才能让并发请求撞到唯一键；
 * 失败清理也需独立提交。唯一索引冲突的兜底同理。</p>
 *
 * @author Bookstore Dev
 * @since 2026-12-04
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DocSubmissionService {

    /** 提交结果：成功时返回成稿页地址，失败时返回可直接展示的中文错误。 */
    public record DocSubmitResult(boolean success, String error, String documentUrl) {
    }

    static final int MAX_SIGNATURE_BYTES = 2 * 1024 * 1024;
    static final int MAX_STUDENT_NAME_LENGTH = 100;
    static final int MAX_CONSENT_TEXT_LENGTH = 1000;

    private static final String PNG_DATA_URL_PREFIX = "data:image/png;base64,";
    private static final byte[] PNG_MAGIC = {
        (byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A
    };
    private static final String PHONE_REGEX = "^1\\d{10}$";
    private static final SecureRandom RANDOM = new SecureRandom();

    private static final String ERROR_ARCHIVE = "文书存档失败，请重试";
    private static final String ERROR_ALREADY_SIGNED = "该学生已签署";
    private static final String ERROR_INVALID_SIGNATURE = "签名无效";
    private static final String ERROR_SELECT_SCHOOL = "请选择有效学校";

    private final DocSubmissionRepository submissionRepo;
    private final QrCodeRepository qrCodeRepo;
    private final CustomerRepository customerRepo;
    private final SchoolRepository schoolRepo;
    private final QrCodeGroupRepository groupRepo;
    private final DocRegionConfigService regionConfigService;
    private final DocTemplateRepository templateRepo;
    private final DocSchemaParser schemaParser;
    private final DocLinkSigner linkSigner;
    private final DocDocumentStorageService storageService;
    private final DocPdfGenerationService pdfGenerationService;
    private final AlertService alertService;
    private final SchoolSelectionService schoolSelectionService;
    private final SchoolSupervisionPhoneService phoneService;
    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;

    /** 是否把 PDF 生成入队异步执行；关闭时整条链路同步生成，作为故障回退开关。 */
    @Value("${app.doc.pdf-async.enabled:true}")
    private boolean pdfAsyncEnabled;

    /** 解析后的学校维度；{@code includeSchoolName} 表示打标事件是否携带 school_name（仅县区/联盟）。 */
    private record SchoolResolution(String schoolId, String schoolName, String error,
                                    boolean includeSchoolName) {
        static SchoolResolution error(String message) {
            return new SchoolResolution(null, null, message, false);
        }
    }

    /**
     * 处理一次提交。所有可预期的拒绝都以 {@link DocSubmitResult} 返回，不抛异常；
     * 仅真正的程序性异常可能抛出，由控制器兜底。
     */
    public DocSubmitResult submit(DocSubmitRequest req) {
        // 1. 签名与地区/模板/schema
        if (req == null || req.qrCodeId() == null || req.customerId() == null) {
            return fail("缺少必要参数");
        }
        if (!linkSigner.verify(req.qrCodeId(), req.customerId(), req.sig())) {
            return fail(ERROR_INVALID_SIGNATURE);
        }
        QrCode qr = qrCodeRepo.findById(req.qrCodeId()).orElse(null);
        if (qr == null) {
            return fail("活码不存在");
        }
        Optional<DocRegionConfig> regionOpt =
            regionConfigService.findEnabled(qr.getRegionCity(), qr.getRegionDistrict());
        if (regionOpt.isEmpty()) {
            return fail("该地区未启用文书表单");
        }
        DocRegionConfig region = regionOpt.get();
        DocTemplate template = templateRepo.findById(region.getTemplateId()).orElse(null);
        if (template == null) {
            return fail("文书模板不存在");
        }
        DocSchema schema;
        try {
            schema = schemaParser.parse(template.getSchemaJson());
        } catch (RuntimeException e) {
            log.error("文书模板 schema 解析失败: template={}", template.getId(), e);
            return fail("文书模板配置异常");
        }

        // 2. 结构校验
        String structuralError = validateStructure(schema, req.fieldData(), req.consent());
        if (structuralError != null) {
            return fail(structuralError);
        }

        // 3. 学校 / 年级 / 班级
        SchoolResolution school = resolveSchool(qr, req);
        if (school.error() != null) {
            return fail(school.error());
        }
        Map<String, Object> fieldData = req.fieldData() == null ? Map.of() : req.fieldData();
        String grade = nonBlank(trimmed(fieldData.get("grade")));
        String className = nonBlank(trimmed(fieldData.get("class")));

        // 4. 学生姓名
        String studentName = nonBlank(trimmed(fieldData.get("studentName")));
        if (studentName == null) {
            return fail("请填写学生姓名");
        }
        String studentNameNorm = DocNameNormalizer.normalize(studentName);
        if (studentNameNorm == null || studentNameNorm.isEmpty()) {
            return fail("请填写学生姓名");
        }
        if (studentNameNorm.length() > MAX_STUDENT_NAME_LENGTH) {
            return fail("学生姓名过长");
        }

        // 5. 签字
        byte[] signaturePng = null;
        String signatureDataUrl = req.signatureDataUrl();
        if (signatureDataUrl == null || signatureDataUrl.isBlank()) {
            if (hasRequiredSignature(schema)) {
                return fail("请签名");
            }
        } else {
            try {
                signaturePng = decodeSignature(signatureDataUrl);
            } catch (IllegalArgumentException e) {
                return fail(e.getMessage());
            }
        }

        // 6. 合并字段与快照，生成不可猜令牌
        String dedupKey = computeDedupKey(req.customerId(), req.qrCodeId(), studentName);
        if (submissionRepo.existsByDedupKey(dedupKey)) {
            return fail(ERROR_ALREADY_SIGNED);
        }

        String schoolPhone = school.schoolId() == null ? null
            : phoneService.findPhone(school.schoolId())
                .map(String::trim).filter(s -> !s.isEmpty()).orElse(null);
        Map<String, Object> archivedFieldData = mergeFieldData(schema, fieldData, school.schoolName(),
            grade, className, req.consent());
        String fieldDataJson;
        String templateSnapshot;
        String regionVarsSnapshot;
        String consentTextSnapshot;
        String viewToken;
        try {
            fieldDataJson = objectMapper.writeValueAsString(archivedFieldData);
            templateSnapshot = DocPdfService.snapshotJson(
                template.getTitle(), template.getSubtitle(), template.getFooterText(), schema);
            Map<String, Object> regionVars = new LinkedHashMap<>();
            Map<String, Object> storedVars = regionConfigService.parseVariables(region);
            if (storedVars != null) {
                regionVars.putAll(storedVars);
            }
            if (schoolPhone != null) {
                regionVars.put("school_supervision_phone", schoolPhone);
            }
            regionVarsSnapshot = objectMapper.writeValueAsString(regionVars);
            consentTextSnapshot = consentText(schema);
            viewToken = newViewToken();
        } catch (Exception e) {
            log.error("文书提交快照序列化失败: qr={}", qr.getId(), e);
            return fail("文书配置异常");
        }

        // 7. 占位（唯一索引抢先占位）
        DocSubmission placeholder = DocSubmission.builder()
            .templateId(template.getId())
            .regionCity(qr.getRegionCity())
            .regionDistrict(qr.getRegionDistrict())
            .customerId(req.customerId())
            .qrCodeId(qr.getId())
            .schoolId(school.schoolId())
            .schoolName(school.schoolName())
            .grade(grade)
            .className(className)
            .studentNameNorm(studentNameNorm)
            .dedupKey(dedupKey)
            .fieldData(fieldDataJson)
            .templateSnapshot(templateSnapshot)
            .regionVarsSnapshot(regionVarsSnapshot)
            .consentTextSnapshot(consentTextSnapshot)
            .viewToken(viewToken)
            .voided(false)
            .build();
        try {
            placeholder = submissionRepo.saveAndFlush(placeholder);
        } catch (DataIntegrityViolationException e) {
            // 只有撞到去重唯一键才算「已签署」；字段超长等其它约束冲突属存档失败，需可重试并告警
            if (isDedupConflict(e)) {
                return fail(ERROR_ALREADY_SIGNED);
            }
            log.warn("文书占位行写入失败（非去重冲突）: qr={}", qr.getId(), e);
            return fail(ERROR_ARCHIVE);
        } catch (RuntimeException e) {
            log.error("文书占位行写入失败: qr={}", qr.getId(), e);
            return fail(ERROR_ARCHIVE);
        }

        // 8. 签字图先同步存 OSS：格式/存储问题仍在提交当下暴露，异步 worker 也能据此重建 PDF
        List<String> storedKeys = new ArrayList<>();
        try {
            if (signaturePng != null) {
                FileStorageService.StoredFile signatureFile = storageService.storeSignature(signaturePng);
                storedKeys.add(signatureFile.key());
                placeholder.setSignatureUrl(signatureFile.url());
                placeholder.setSignatureKey(signatureFile.key());
                placeholder = submissionRepo.save(placeholder);
            }
        } catch (RuntimeException e) {
            log.error("文书签字图存档失败: qr={}, submission={}", qr.getId(), placeholder.getId(), e);
            cleanupFiles(storedKeys);
            deletePlaceholder(placeholder);
            sendArchiveAlert(qr.getId(), e.getMessage());
            return fail(ERROR_ARCHIVE);
        }

        // 9. PDF：默认入队异步生成；入队失败或显式关闭异步时回退同步生成（行为同旧版）
        if (!pdfAsyncEnabled || !enqueuePdf(placeholder)) {
            if (!generateInline(placeholder, signaturePng, storedKeys)) {
                return fail(ERROR_ARCHIVE);
            }
        }

        // 10. 成功：县区码转接 + 打标事件（均尽力而为，不影响提交结果）
        if (schoolSelectionService.isCountyCode(qr)) {
            try {
                Customer customer = customerRepo.findById(req.customerId()).orElse(null);
                if (customer != null) {
                    String fromUserid = customer.getCurrentAgent() != null
                        ? customer.getCurrentAgent() : customer.getAddedAgent();
                    schoolSelectionService.initiateCountyTransfer(req.customerId(), fromUserid,
                        customer.getExternalUserid(), school.schoolId(), school.schoolName());
                }
            } catch (RuntimeException e) {
                log.warn("县区码转接失败: customer={}", req.customerId(), e);
            }
        }
        dispatchTagEvent(req.customerId(), placeholder, school, template.getId());

        // 11. 返回成稿页
        return new DocSubmitResult(true, null, "/doc/signed/" + viewToken);
    }

    /** 去重键：{@code customerId:qrCodeId:规范化姓名}。 */
    public String computeDedupKey(Long customerId, Long qrCodeId, String studentName) {
        return customerId + ":" + qrCodeId + ":" + DocNameNormalizer.normalize(studentName);
    }

    // ==================== 校验 ====================

    /** 结构校验；返回 null 表示通过，否则返回中文错误。 */
    private String validateStructure(DocSchema schema, Map<String, Object> fieldData,
                                     Map<String, Boolean> consent) {
        Map<String, Object> fd = fieldData == null ? Map.of() : fieldData;
        if (schema == null || schema.sections() == null) {
            return null;
        }
        for (int s = 0; s < schema.sections().size(); s++) {
            Section section = schema.sections().get(s);
            if (section == null || section.blocks() == null) {
                continue;
            }
            for (int b = 0; b < section.blocks().size(); b++) {
                Block block = section.blocks().get(b);
                if (block == null) {
                    continue;
                }
                String type = block.type() == null ? "" : block.type();
                if ("field".equals(type)) {
                    String error = validateField(block, fd);
                    if (error != null) {
                        return error;
                    }
                } else if ("consent".equals(type)) {
                    if (Boolean.TRUE.equals(block.required())
                        && !Boolean.TRUE.equals(consent == null ? null : consent.get(schema.consentKey(s, b)))) {
                        return "请勾选同意项";
                    }
                } else if ("date".equals(type)) {
                    String mode = block.mode() == null ? "auto" : block.mode();
                    if ("input".equals(mode)) {
                        Object raw = fd.get(schema.dateKey(s, b));
                        if (isBlankValue(raw)) {
                            if (Boolean.TRUE.equals(block.required())) {
                                return "请填写日期";
                            }
                        } else if (!parsesDate(raw)) {
                            return "日期格式不正确";
                        }
                    }
                }
            }
        }
        return null;
    }

    private String validateField(Block block, Map<String, Object> fd) {
        String name = block.name();
        if ("studentName".equals(name)) {
            // 由第 4 步统一校验，保证「请填写学生姓名」等精确文案
            return null;
        }
        String input = block.input() == null ? "" : block.input();
        if ("standard".equals(input) && "school".equals(name)) {
            // 学校由活码/真实学校解析，必填天然满足
            return null;
        }
        Object value = fd.get(name);
        boolean required = Boolean.TRUE.equals(block.required());
        String label = nonBlank(block.label()) != null ? block.label() : name;

        if (isBlankValue(value)) {
            return required ? "请填写" + label : null;
        }
        switch (input) {
            case "phone" -> {
                if (!String.valueOf(value).matches(PHONE_REGEX)) {
                    return "手机号格式不正确";
                }
            }
            case "select" -> {
                if (!(value instanceof String) || block.options() == null
                    || !block.options().contains(value)) {
                    return "「" + label + "」选项不合法";
                }
            }
            case "multiselect" -> {
                List<?> values = asList(value);
                if (values == null) {
                    return "「" + label + "」选项不合法";
                }
                if (block.options() != null) {
                    for (Object item : values) {
                        if (!(item instanceof String) || !block.options().contains(item)) {
                            return "「" + label + "」选项不合法";
                        }
                    }
                }
            }
            case "date" -> {
                if (!parsesDate(value)) {
                    return "「" + label + "」日期格式不正确";
                }
            }
            default -> {
                // standard grade/class、text：只做长度校验
            }
        }
        if (block.maxLength() != null
            && ("text".equals(input) || "phone".equals(input) || "standard".equals(input))) {
            if (String.valueOf(value).length() > block.maxLength()) {
                return "「" + label + "」内容过长";
            }
        }
        return null;
    }

    // ==================== 学校解析 ====================

    private SchoolResolution resolveSchool(QrCode qr, DocSubmitRequest req) {
        if (schoolSelectionService.isCountyCode(qr)) {
            String schoolId = nonBlank(trimmed(req.schoolId()));
            if (schoolId == null) {
                return SchoolResolution.error(ERROR_SELECT_SCHOOL);
            }
            School school = schoolRepo.findBySchoolIdAndDeletedFalse(schoolId).orElse(null);
            if (school == null) {
                return SchoolResolution.error(ERROR_SELECT_SCHOOL);
            }
            if (!Objects.equals(trimmed(school.getRegionCity()), trimmed(qr.getRegionCity()))
                || !Objects.equals(trimmed(school.getRegionDistrict()), trimmed(qr.getRegionDistrict()))) {
                return SchoolResolution.error("该学校不在当前地区");
            }
            return new SchoolResolution(school.getSchoolId(), school.getSchoolName(), null, true);
        }

        // 联盟/学区码：分组 schoolList 非空且包含请求学校名
        if (qr.getGroupId() != null) {
            QrCodeGroup group = groupRepo.findById(qr.getGroupId()).orElse(null);
            if (group != null && group.getSchoolList() != null && !group.getSchoolList().isBlank()) {
                String requested = nonBlank(trimmed(req.schoolName()));
                if (requested == null || !containsSchoolLine(group.getSchoolList(), requested)) {
                    return SchoolResolution.error(ERROR_SELECT_SCHOOL);
                }
                // 学校名已校验，但请求里的 schoolId 不可信：按名称在活码地区内解析真实学校。
                // 解析不到则 schoolId 存 null 且跳过监督电话，绝不回退到客户端值。
                School real = findSchoolByNameInRegion(qr, requested);
                if (real == null) {
                    return new SchoolResolution(null, requested, null, true);
                }
                return new SchoolResolution(real.getSchoolId(), nonBlank(trimmed(real.getSchoolName())),
                    null, true);
            }
        }

        // 学校级活码：默认锁定活码学校。再签场景（add=1）家长可为其他学校的孩子签署，
        // 允许提交本地区内校验过的真实学校；解析不到的 schoolId 视为伪造并回退活码学校，
        // 能解析但属其他地区的明确拒绝，避免把文书存到外区学校名下。
        String requestedSchoolId = nonBlank(trimmed(req.schoolId()));
        if (requestedSchoolId != null
            && !Objects.equals(requestedSchoolId, trimmed(qr.getSchoolId()))) {
            School school = schoolRepo.findBySchoolIdAndDeletedFalse(requestedSchoolId).orElse(null);
            if (school == null) {
                return new SchoolResolution(qr.getSchoolId(), qr.getSchoolName(), null, false);
            }
            if (!Objects.equals(trimmed(school.getRegionCity()), trimmed(qr.getRegionCity()))
                || !Objects.equals(trimmed(school.getRegionDistrict()), trimmed(qr.getRegionDistrict()))) {
                return SchoolResolution.error("该学校不在当前地区");
            }
            return new SchoolResolution(school.getSchoolId(), nonBlank(trimmed(school.getSchoolName())),
                null, true);
        }
        return new SchoolResolution(qr.getSchoolId(), qr.getSchoolName(), null, false);
    }

    /** 在活码所属市州/区县内按学校名精确解析真实学校；未找到返回 null。 */
    private School findSchoolByNameInRegion(QrCode qr, String schoolName) {
        List<School> schools = schoolRepo
            .findByRegionCityAndRegionDistrictAndDeletedFalseOrderBySchoolName(
                qr.getRegionCity(), qr.getRegionDistrict());
        if (schools == null) {
            return null;
        }
        for (School school : schools) {
            if (school != null && schoolName.equals(trimmed(school.getSchoolName()))) {
                return school;
            }
        }
        return null;
    }

    /** 与 SchoolSelectionService 的私有逻辑一致：schoolList 一行一个学校名，精确匹配整行。 */
    private static boolean containsSchoolLine(String schoolList, String schoolName) {
        for (String line : schoolList.split("\n")) {
            if (line.strip().equals(schoolName)) {
                return true;
            }
        }
        return false;
    }

    // ==================== 快照与事件 ====================

    private Map<String, Object> mergeFieldData(DocSchema schema, Map<String, Object> fieldData,
                                               String schoolName, String grade, String className,
                                               Map<String, Boolean> consent) {
        Map<String, Object> merged = new LinkedHashMap<>();
        merged.putAll(fieldData);
        if (schoolName != null) {
            merged.put("school", schoolName);
        }
        if (grade != null) {
            merged.put("grade", grade);
        }
        if (className != null) {
            merged.put("class", className);
        }
        if (schema != null && schema.sections() != null) {
            for (int s = 0; s < schema.sections().size(); s++) {
                Section section = schema.sections().get(s);
                if (section == null || section.blocks() == null) {
                    continue;
                }
                for (int b = 0; b < section.blocks().size(); b++) {
                    Block block = section.blocks().get(b);
                    if (block == null) {
                        continue;
                    }
                    String type = block.type() == null ? "" : block.type();
                    if ("consent".equals(type)) {
                        merged.put(schema.consentKey(s, b),
                            Boolean.TRUE.equals(consent == null ? null : consent.get(schema.consentKey(s, b))));
                    } else if ("date".equals(type) && "input".equals(block.mode())) {
                        Object value = fieldData.get(schema.dateKey(s, b));
                        if (value != null) {
                            merged.put(schema.dateKey(s, b), value);
                        }
                    }
                }
            }
        }
        return merged;
    }

    /** 所有 consent 块文案以换行连接，超长按列宽截断。 */
    private String consentText(DocSchema schema) {
        if (schema == null || schema.sections() == null) {
            return null;
        }
        List<String> texts = new ArrayList<>();
        for (Section section : schema.sections()) {
            if (section == null || section.blocks() == null) {
                continue;
            }
            for (Block block : section.blocks()) {
                if (block != null && "consent".equals(block.type())
                    && block.text() != null && !block.text().isBlank()) {
                    texts.add(block.text());
                }
            }
        }
        if (texts.isEmpty()) {
            return null;
        }
        String joined = String.join("\n", texts);
        return joined.length() > MAX_CONSENT_TEXT_LENGTH
            ? joined.substring(0, MAX_CONSENT_TEXT_LENGTH) : joined;
    }

    private static boolean hasRequiredSignature(DocSchema schema) {
        if (schema == null || schema.sections() == null) {
            return false;
        }
        for (Section section : schema.sections()) {
            if (section == null || section.blocks() == null) {
                continue;
            }
            for (Block block : section.blocks()) {
                if (block != null && "signature".equals(block.type())
                    && Boolean.TRUE.equals(block.required())) {
                    return true;
                }
            }
        }
        return false;
    }

    // ==================== PDF 异步与回退 ====================

    /**
     * 把 PDF 生成任务投递到 Redis Stream。
     *
     * <p>返回 {@code false} 表示投递失败，调用方应回退为同步生成 ——
     * 绝不把「已提交但没有 PDF 任务」的行留在库里。</p>
     */
    private boolean enqueuePdf(DocSubmission submission) {
        try {
            redisTemplate.opsForStream().add(RedisConfig.DOCPDF_STREAM_KEY,
                Map.of("submission_id", String.valueOf(submission.getId())));
            return true;
        } catch (RuntimeException e) {
            log.warn("文书 PDF 入队失败，回退同步生成: submission={}", submission.getId(), e);
            return false;
        }
    }

    /** 同步生成 PDF；失败时沿用旧语义：清理占位与已存文件并告警，返回 false。 */
    private boolean generateInline(DocSubmission submission, byte[] signaturePng, List<String> storedKeys) {
        try {
            pdfGenerationService.generateAndStore(submission, signaturePng);
            return true;
        } catch (RuntimeException e) {
            log.error("文书存档失败: qr={}, submission={}", submission.getQrCodeId(), submission.getId(), e);
            cleanupFiles(storedKeys);
            deletePlaceholder(submission);
            sendArchiveAlert(submission.getQrCodeId(), e.getMessage());
            return false;
        }
    }

    private void dispatchTagEvent(Long customerId, DocSubmission submission,
                                  SchoolResolution school, Long templateId) {
        try {
            Customer customer = customerRepo.findById(customerId).orElse(null);
            if (customer == null) {
                return;
            }
            String userid = customer.getCurrentAgent() != null
                ? customer.getCurrentAgent() : customer.getAddedAgent();
            Map<String, Object> event = new LinkedHashMap<>();
            event.put("type", "doc_submit");
            event.put("external_userid", customer.getExternalUserid());
            event.put("userid", userid);
            event.put("doc_template_id", String.valueOf(templateId));
            event.put("doc_submission_id",
                submission.getId() == null ? null : String.valueOf(submission.getId()));
            if (school.includeSchoolName() && school.schoolName() != null
                && !school.schoolName().isBlank()) {
                event.put("school_name", school.schoolName());
            }
            redisTemplate.opsForStream().add(RedisConfig.TAG_STREAM_KEY,
                Map.of("event", objectMapper.writeValueAsString(event)));
        } catch (Exception e) {
            log.warn("文书打标事件投递失败: submission={}", submission.getId(), e);
        }
    }

    // ==================== 失败清理 ====================

    private void deletePlaceholder(DocSubmission placeholder) {
        if (placeholder == null || placeholder.getId() == null) {
            return;
        }
        try {
            submissionRepo.delete(placeholder);
        } catch (RuntimeException e) {
            log.warn("删除文书占位行失败: id={}", placeholder.getId(), e);
        }
    }

    private void cleanupFiles(List<String> keys) {
        for (String key : keys) {
            if (key == null) {
                continue;
            }
            try {
                storageService.deleteByKey(key);
            } catch (RuntimeException e) {
                log.warn("删除文书文件失败: key={}", key, e);
            }
        }
    }

    private void sendArchiveAlert(Long qrCodeId, String error) {
        try {
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("qrCodeId", qrCodeId);
            detail.put("error", error);
            alertService.createAlert(null, "doc_storage_failed",
                AgentAlert.AlertSeverity.high, detail, AgentAlert.AutoAction.none, qrCodeId);
        } catch (RuntimeException e) {
            log.warn("文书存档失败告警创建失败: qr={}", qrCodeId, e);
        }
    }

    // ==================== 小工具 ====================

    private static byte[] decodeSignature(String dataUrl) {
        if (!dataUrl.startsWith(PNG_DATA_URL_PREFIX)) {
            throw new IllegalArgumentException("签字格式无效");
        }
        byte[] bytes;
        try {
            bytes = Base64.getDecoder().decode(dataUrl.substring(PNG_DATA_URL_PREFIX.length()));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("签字格式无效");
        }
        if (bytes.length == 0) {
            throw new IllegalArgumentException("请签名");
        }
        if (bytes.length > MAX_SIGNATURE_BYTES) {
            throw new IllegalArgumentException("签字图片过大");
        }
        if (bytes.length < PNG_MAGIC.length) {
            throw new IllegalArgumentException("签字格式无效");
        }
        for (int i = 0; i < PNG_MAGIC.length; i++) {
            if (bytes[i] != PNG_MAGIC[i]) {
                throw new IllegalArgumentException("签字格式无效");
            }
        }
        return bytes;
    }

    private static String newViewToken() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static boolean parsesDate(Object value) {
        try {
            LocalDate.parse(String.valueOf(value));
            return true;
        } catch (DateTimeParseException e) {
            return false;
        }
    }

    private static List<?> asList(Object value) {
        if (value instanceof Collection<?> collection) {
            return new ArrayList<>(collection);
        }
        if (value instanceof Object[] array) {
            return Arrays.asList(array);
        }
        return null;
    }

    private static boolean isBlankValue(Object value) {
        if (value == null) {
            return true;
        }
        if (value instanceof String s) {
            return s.isBlank();
        }
        if (value instanceof Collection<?> collection) {
            return collection.isEmpty();
        }
        return false;
    }

    private static String trimmed(Object value) {
        if (value == null) {
            return null;
        }
        return String.valueOf(value).trim();
    }

    private static String nonBlank(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    /**
     * 判断数据完整性异常是否由去重唯一键 {@code uk_doc_dedup} 冲突引起。
     *
     * <p>H2 与 MySQL 的报错信息都会带上约束名，沿 cause 链找到最具体的根因后匹配约束名即可；
     * 匹配不到（如字段超长、非空约束）一律视为普通存档失败，避免误报「已签署」。</p>
     */
    private static boolean isDedupConflict(DataIntegrityViolationException e) {
        Throwable current = e;
        while (current != null) {
            String message = current.getMessage();
            if (message != null && message.contains("uk_doc_dedup")) {
                return true;
            }
            Throwable cause = current.getCause();
            if (cause == current) {
                break;
            }
            current = cause;
        }
        return false;
    }

    private static DocSubmitResult fail(String error) {
        return new DocSubmitResult(false, error, null);
    }
}
