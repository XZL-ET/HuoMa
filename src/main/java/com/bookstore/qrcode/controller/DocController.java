package com.bookstore.qrcode.controller;

import com.bookstore.qrcode.dto.DocSubmitRequest;
import com.bookstore.qrcode.entity.DocRegionConfig;
import com.bookstore.qrcode.entity.DocSubmission;
import com.bookstore.qrcode.entity.DocTemplate;
import com.bookstore.qrcode.entity.QrCode;
import com.bookstore.qrcode.entity.QrCodeGroup;
import com.bookstore.qrcode.entity.School;
import com.bookstore.qrcode.repository.DocSubmissionRepository;
import com.bookstore.qrcode.repository.QrCodeGroupRepository;
import com.bookstore.qrcode.repository.QrCodeRepository;
import com.bookstore.qrcode.repository.SchoolRepository;
import com.bookstore.qrcode.service.DocDocumentStorageService;
import com.bookstore.qrcode.service.DocLinkSigner;
import com.bookstore.qrcode.service.DocPdfService;
import com.bookstore.qrcode.service.DocRegionConfigService;
import com.bookstore.qrcode.service.DocSubmissionService;
import com.bookstore.qrcode.service.DocTemplateService;
import com.bookstore.qrcode.service.SchoolSelectionService;
import com.bookstore.qrcode.service.SchoolSupervisionPhoneService;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * 家长端文书接口与页面。
 *
 * <p>公开路由：{@code GET /doc/{qrCodeId}?c=&sig=&add=1} 填写页（签名校验、启用地区兜底、
 * 已签跳转/列表）、{@code GET /api/doc/school-info} 学校监督电话与年级、{@code GET /doc/signed/{token}}
 * 成稿页与 {@code /file} 内联 PDF。提交 {@code POST /api/doc/submit} 的校验与存档逻辑全部下沉到
 * {@link DocSubmissionService}，本控制器只负责页面编排与 JSON 兜底。</p>
 *
 * <p>成稿页与 PDF 仅凭不可猜的 {@code view_token} 访问；作废单不提供文件（404）。</p>
 *
 * @author Bookstore Dev
 * @since 2026-12-04
 */
@Slf4j
@Controller
@RequiredArgsConstructor
public class DocController {

    private static final String MODE_LOCKED = "LOCKED";
    private static final String MODE_COUNTY = "COUNTY";
    private static final String MODE_ALLIANCE = "ALLIANCE";
    private static final DateTimeFormatter SIGNED_AT_FORMAT =
        DateTimeFormatter.ofPattern("yyyy年MM月dd日 HH:mm");

    private final DocSubmissionService submissionService;
    private final DocRegionConfigService regionConfigService;
    private final DocTemplateService templateService;
    private final DocSubmissionRepository submissionRepo;
    private final DocDocumentStorageService storageService;
    private final DocLinkSigner linkSigner;
    private final SchoolSupervisionPhoneService phoneService;
    private final SchoolSelectionService schoolSelectionService;
    private final SchoolRepository schoolRepo;
    private final QrCodeGroupRepository groupRepo;
    private final QrCodeRepository qrCodeRepo;
    private final ObjectMapper objectMapper;

    // ==================== 提交 ====================

    /** 提交文书：返回 {@code {success, error, documentUrl}}；异常兜底为成功=false。 */
    @PostMapping("/api/doc/submit")
    @ResponseBody
    public Map<String, Object> submit(@RequestBody DocSubmitRequest request) {
        Map<String, Object> result = new LinkedHashMap<>();
        try {
            DocSubmissionService.DocSubmitResult submitted = submissionService.submit(request);
            result.put("success", submitted.success());
            result.put("error", submitted.error());
            result.put("documentUrl", submitted.documentUrl());
        } catch (Exception e) {
            log.error("文书提交异常", e);
            result.put("success", false);
            result.put("error", "提交失败，请稍后重试");
            result.put("documentUrl", null);
        }
        return result;
    }

    // ==================== 填写页 ====================

    /**
     * 家长填写页。参数缺失或签名无效 → 友好错误页（200）；地区未启用 → 回旧收集表单；
     * 已有有效提交且未带 {@code add=1} → 单份跳成稿页、多份展示已签列表。
     */
    @GetMapping("/doc/{qrCodeId}")
    public String fill(@PathVariable String qrCodeId,
                       @RequestParam(value = "c", required = false) String c,
                       @RequestParam(value = "sig", required = false) String sig,
                       @RequestParam(value = "add", required = false) String add,
                       Model model) {
        Long id = parseLong(qrCodeId);
        Long customerId = parseLong(c);
        if (id == null || customerId == null || isBlank(sig) || !linkSigner.verify(id, customerId, sig)) {
            return "doc/error";
        }
        QrCode qr = qrCodeRepo.findById(id).orElse(null);
        if (qr == null) {
            return "doc/error";
        }

        Optional<DocRegionConfig> regionOpt =
            regionConfigService.findEnabled(qr.getRegionCity(), qr.getRegionDistrict());
        if (regionOpt.isEmpty()) {
            return "redirect:/form/" + id + "?c=" + customerId;
        }

        List<DocSubmission> existing =
            submissionRepo.findByCustomerIdAndQrCodeIdAndVoidedFalseOrderBySubmittedAtAsc(customerId, id);
        boolean addAnother = "1".equals(add);
        if (!addAnother && existing != null && !existing.isEmpty()) {
            if (existing.size() == 1) {
                return "redirect:/doc/signed/" + existing.get(0).getViewToken();
            }
            model.addAttribute("rows", signedRows(existing));
            model.addAttribute("addUrl", addStudentUrl(id, customerId, sig));
            return "doc/already-signed";
        }

        DocRegionConfig region = regionOpt.get();
        DocTemplate template = templateService.get(region.getTemplateId());

        // 学校模式：分组 schoolList 非空 → 联盟；县区码 → 县区级联；否则锁定活码学校
        String schoolMode = MODE_LOCKED;
        List<String> schoolList = new ArrayList<>();
        QrCodeGroup group = qr.getGroupId() == null
            ? null : groupRepo.findById(qr.getGroupId()).orElse(null);
        if (group != null && !isBlank(group.getSchoolList())) {
            schoolMode = MODE_ALLIANCE;
            for (String line : group.getSchoolList().split("\n")) {
                String name = line.strip();
                if (!name.isEmpty()) {
                    schoolList.add(name);
                }
            }
        } else if (schoolSelectionService.isCountyCode(qr)) {
            schoolMode = MODE_COUNTY;
        }

        Map<String, Object> lockedInfo = new LinkedHashMap<>();
        if (MODE_LOCKED.equals(schoolMode)) {
            String lockedPhone = phoneService.findPhone(qr.getSchoolId()).orElse("");
            List<String> lockedGrades = schoolSelectionService.listGradesForSchool(qr.getSchoolId());
            lockedInfo.put("schoolId", qr.getSchoolId());
            lockedInfo.put("schoolName", qr.getSchoolName());
            lockedInfo.put("supervisionPhone", lockedPhone);
            lockedInfo.put("grades", lockedGrades == null
                ? SchoolSelectionService.ALL_GRADES : lockedGrades);
            model.addAttribute("lockedSchoolName", qr.getSchoolName());
        }

        model.addAttribute("qrCodeId", id);
        model.addAttribute("customerId", customerId);
        model.addAttribute("sig", sig);
        model.addAttribute("title", template.getTitle());
        model.addAttribute("subtitle", template.getSubtitle());
        model.addAttribute("schemaJson", template.getSchemaJson() == null
            ? "{\"sections\":[]}" : template.getSchemaJson());
        model.addAttribute("regionVarsJson", region.getVariables() == null
            ? "{}" : region.getVariables());
        model.addAttribute("schoolMode", schoolMode);
        // 再签（add=1）且学校活码：展示区内选校，默认本校；首次签署仍锁定本校
        model.addAttribute("addSchoolSwitch", addAnother && MODE_LOCKED.equals(schoolMode));
        model.addAttribute("lockedSchoolInfoJson", toJson(lockedInfo));
        model.addAttribute("schoolList", schoolList);
        model.addAttribute("countyCode", MODE_COUNTY.equals(schoolMode));
        model.addAttribute("district", qr.getRegionDistrict());
        return "doc/fill";
    }

    // ==================== 学校信息 ====================

    /**
     * 学校监督电话与年级选项（匿名）。学校必须落在活码所在市/区县内；解析不到时返回空电话/空学校名/空 ID
     * 与 12 年级全集，不回显未经验证的 {@code schoolId} 或 {@code schoolName}。
     */
    @GetMapping("/api/doc/school-info")
    @ResponseBody
    public Map<String, Object> schoolInfo(@RequestParam("qrCodeId") String qrCodeId,
                                          @RequestParam(value = "schoolId", required = false) String schoolId,
                                          @RequestParam(value = "schoolName", required = false) String schoolName) {
        Map<String, Object> result = new LinkedHashMap<>();
        Long id = parseLong(qrCodeId);
        QrCode qr = id == null ? null : qrCodeRepo.findById(id).orElse(null);

        School resolved = null;
        if (qr != null) {
            if (!isBlank(schoolId)) {
                School school = schoolRepo.findBySchoolIdAndDeletedFalse(schoolId.trim()).orElse(null);
                if (school != null && sameRegion(school, qr)) {
                    resolved = school;
                }
            } else if (!isBlank(schoolName)) {
                resolved = findSchoolByNameInRegion(qr, schoolName.trim());
            }
        }

        String resolvedId = resolved == null ? "" : resolved.getSchoolId();
        // 解析不到学校时不回显请求里未经校验的学校名，避免把伪造输入原样返回
        String resolvedName = resolved == null ? "" : resolved.getSchoolName();
        String phone = resolvedId.isEmpty() ? "" : phoneService.findPhone(resolvedId).orElse("");
        List<String> grades = resolvedId.isEmpty()
            ? SchoolSelectionService.ALL_GRADES
            : schoolSelectionService.listGradesForSchool(resolvedId);

        result.put("schoolId", resolvedId);
        result.put("schoolName", resolvedName);
        result.put("supervisionPhone", phone);
        result.put("grades", grades == null ? SchoolSelectionService.ALL_GRADES : grades);
        return result;
    }

    // ==================== 成稿页 ====================

    /** 成稿页：仅凭不可猜令牌访问；作废单显示提示，无有效提交时给重新签署入口。 */
    @GetMapping("/doc/signed/{token}")
    public String signed(@PathVariable String token, Model model) {
        DocSubmission submission = submissionRepo.findByViewToken(token)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        boolean voided = Boolean.TRUE.equals(submission.getVoided());

        model.addAttribute("voided", voided);
        model.addAttribute("title", snapshotTitle(submission));
        model.addAttribute("studentName", fieldValue(submission.getFieldData(), "studentName"));
        model.addAttribute("parentName", fieldValue(submission.getFieldData(), "parentName"));
        model.addAttribute("schoolName", submission.getSchoolName());
        model.addAttribute("grade", submission.getGrade());
        model.addAttribute("className", submission.getClassName());
        model.addAttribute("submittedAtText", submission.getSubmittedAt() == null
            ? "" : SIGNED_AT_FORMAT.format(submission.getSubmittedAt()));
        model.addAttribute("fileUrl", "/doc/signed/" + token + "/file");
        model.addAttribute("pdfReady", !isBlank(submission.getPdfKey()));

        if (!voided && submission.getCustomerId() != null && submission.getQrCodeId() != null) {
            String sig = linkSigner.sign(submission.getQrCodeId(), submission.getCustomerId());
            model.addAttribute("addUrl", addStudentUrl(
                submission.getQrCodeId(), submission.getCustomerId(), sig));
        }

        if (voided && submission.getCustomerId() != null && submission.getQrCodeId() != null) {
            List<DocSubmission> valid = submissionRepo
                .findByCustomerIdAndQrCodeIdAndVoidedFalseOrderBySubmittedAtAsc(
                    submission.getCustomerId(), submission.getQrCodeId());
            if (valid == null || valid.isEmpty()) {
                String sig = linkSigner.sign(submission.getQrCodeId(), submission.getCustomerId());
                model.addAttribute("reSignUrl", addStudentUrl(
                    submission.getQrCodeId(), submission.getCustomerId(), sig));
            }
        }
        return "doc/signed";
    }

    /** 成稿 PDF 内联返回；令牌不存在、已作废或文件缺失一律 404。 */
    @GetMapping("/doc/signed/{token}/file")
    public ResponseEntity<byte[]> signedFile(@PathVariable String token) {
        DocSubmission submission = submissionRepo.findByViewToken(token).orElse(null);
        if (submission == null || Boolean.TRUE.equals(submission.getVoided())
            || isBlank(submission.getPdfKey())) {
            return ResponseEntity.notFound().build();
        }
        try {
            byte[] bytes = storageService.readByKey(submission.getPdfKey());
            if (bytes == null || bytes.length == 0) {
                return ResponseEntity.notFound().build();
            }
            return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_PDF_VALUE)
                .header(HttpHeaders.CONTENT_DISPOSITION, "inline; filename=\"confirmation.pdf\"")
                .body(bytes);
        } catch (RuntimeException e) {
            log.warn("读取成稿 PDF 失败: token={}", token, e);
            return ResponseEntity.notFound().build();
        }
    }

    // ==================== 辅助 ====================

    /** 已签列表行：学生、学校/年级/班级、签署时间、成稿链接；作为 Map 供 Thymeleaf 属性访问。 */
    private List<Map<String, Object>> signedRows(List<DocSubmission> submissions) {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (DocSubmission submission : submissions) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("studentName", fieldValue(submission.getFieldData(), "studentName"));
            row.put("schoolLine", joinedSchoolLine(submission));
            row.put("signedAtText", submission.getSubmittedAt() == null
                ? "" : SIGNED_AT_FORMAT.format(submission.getSubmittedAt()));
            row.put("signedUrl", "/doc/signed/" + submission.getViewToken());
            rows.add(row);
        }
        return rows;
    }

    private static String joinedSchoolLine(DocSubmission submission) {
        List<String> parts = new ArrayList<>();
        if (!isBlank(submission.getSchoolName())) {
            parts.add(submission.getSchoolName());
        }
        if (!isBlank(submission.getGrade())) {
            parts.add(submission.getGrade());
        }
        if (!isBlank(submission.getClassName())) {
            parts.add(submission.getClassName());
        }
        return String.join(" · ", parts);
    }

    private static String addStudentUrl(Long qrCodeId, Long customerId, String sig) {
        return "/doc/" + qrCodeId + "?c=" + customerId + "&sig=" + sig + "&add=1";
    }

    private static String snapshotTitle(DocSubmission submission) {
        try {
            DocPdfService.TemplateSnapshot snapshot =
                DocPdfService.parseSnapshot(submission.getTemplateSnapshot());
            if (snapshot != null && !isBlank(snapshot.title())) {
                return snapshot.title();
            }
        } catch (RuntimeException e) {
            log.warn("成稿页模板快照解析失败: submission={}", submission.getId(), e);
        }
        return "确认单";
    }

    private String fieldValue(String fieldDataJson, String key) {
        if (isBlank(fieldDataJson)) {
            return "";
        }
        try {
            Map<?, ?> map = objectMapper.readValue(fieldDataJson, Map.class);
            Object value = map.get(key);
            return value == null ? "" : String.valueOf(value);
        } catch (Exception e) {
            return "";
        }
    }

    private School findSchoolByNameInRegion(QrCode qr, String schoolName) {
        if (qr.getRegionCity() == null || qr.getRegionDistrict() == null) {
            return null;
        }
        List<School> schools = schoolRepo
            .findByRegionCityAndRegionDistrictAndDeletedFalseOrderBySchoolName(
                qr.getRegionCity(), qr.getRegionDistrict());
        if (schools == null) {
            return null;
        }
        for (School school : schools) {
            if (school != null && schoolName.equals(
                school.getSchoolName() == null ? null : school.getSchoolName().trim())) {
                return school;
            }
        }
        return null;
    }

    private static boolean sameRegion(School school, QrCode qr) {
        return Objects.equals(trimmed(school.getRegionCity()), trimmed(qr.getRegionCity()))
            && Objects.equals(trimmed(school.getRegionDistrict()), trimmed(qr.getRegionDistrict()));
    }

    private String toJson(Map<String, Object> value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception e) {
            return "{}";
        }
    }

    private static String trimmed(String value) {
        return value == null ? null : value.trim();
    }

    private static Long parseLong(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Long.valueOf(value.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
