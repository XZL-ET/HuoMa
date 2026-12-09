package com.bookstore.qrcode.service;

import com.bookstore.qrcode.dto.DocSchema;
import com.bookstore.qrcode.entity.DocSubmission;
import com.bookstore.qrcode.repository.DocSubmissionRepository;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 从提交行存档的快照重建并存储成稿 PDF。
 *
 * <p>提交链路在异步模式下只返回令牌，由 {@code DocPdfWorker} 调用本服务补齐 PDF；
 * Redis 不可用时提交链路直接同步调用本服务回退。两条路径共用同一实现，保证产物一致。</p>
 *
 * <p>幂等：{@code pdfKey} 已存在时直接返回，重复投递不会重复渲染。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DocPdfGenerationService {

    private final DocSubmissionRepository submissionRepo;
    private final DocDocumentStorageService storageService;
    private final DocPdfService pdfService;
    private final ObjectMapper objectMapper;

    /** 读取签字图后生成；签名键为空表示该模板不要求签字。 */
    public DocSubmission generateAndStore(DocSubmission submission) {
        byte[] signaturePng = null;
        if (!isBlank(submission.getSignatureKey())) {
            signaturePng = storageService.readByKey(submission.getSignatureKey());
        }
        return generateAndStore(submission, signaturePng);
    }

    /** 使用调用方已持有的签字字节生成，避免同步回退时再次下载 OSS。 */
    public DocSubmission generateAndStore(DocSubmission submission, byte[] signaturePng) {
        if (submission == null) {
            throw new IllegalArgumentException("文书提交不能为空");
        }
        if (!isBlank(submission.getPdfKey())) {
            return submission;
        }
        DocPdfService.TemplateSnapshot snapshot = parseSnapshot(submission.getTemplateSnapshot());
        Map<String, Object> fieldData = parseFieldData(submission.getFieldData());
        Map<String, Object> regionVars = parseRegionVars(submission.getRegionVarsSnapshot());
        String schoolPhone = regionVars.get("school_supervision_phone") instanceof String s ? s : null;

        byte[] pdfBytes = pdfService.render(new DocPdfService.DocPdfContext(
            snapshot.title(), snapshot.subtitle(), snapshot.footerText(), snapshot.schema(),
            fieldData, regionVars, submission.getSchoolName(), submission.getGrade(),
            submission.getClassName(), schoolPhone, signaturePng,
            submission.getSubmittedAt() == null ? LocalDateTime.now() : submission.getSubmittedAt()));
        List<byte[]> catalogImages = loadCatalogImages(snapshot.schema(), regionVars, submission.getGrade());
        if (!catalogImages.isEmpty()) {
            pdfBytes = pdfService.appendImages(pdfBytes, catalogImages);
        }
        FileStorageService.StoredFile pdfFile = storageService.storePdf(pdfBytes);
        submission.setPdfUrl(pdfFile.url());
        submission.setPdfKey(pdfFile.key());
        return submissionRepo.save(submission);
    }

    /**
     * 从地区变量快照按模板顺序解析各文件链接块对应提交年级的目录页图片，按 key 从 OSS 读取。
     * 非 byGrade 取变量自身的 {@code images}；byGrade 取 {@code grades[提交年级].images}。
     * 任一图片读取失败（返回 null）则跳过该页，不阻断确认单存档。
     */
    private List<byte[]> loadCatalogImages(DocSchema schema, Map<String, Object> regionVars, String grade) {
        if (schema == null || schema.sections() == null || regionVars == null) {
            return List.of();
        }
        List<byte[]> images = new ArrayList<>();
        for (DocSchema.Section section : schema.sections()) {
            if (section == null || section.blocks() == null) {
                continue;
            }
            for (DocSchema.Block block : section.blocks()) {
                if (block == null || !"link".equals(block.type()) || block.key() == null) {
                    continue;
                }
                Object value = regionVars.get(block.key());
                if (block.byGrade()) {
                    value = resolveGrade(value, grade);
                }
                collectImageBytes(value, images);
            }
        }
        return images;
    }

    private static Object resolveGrade(Object value, String grade) {
        if (value instanceof Map<?, ?> outer && outer.get("grades") instanceof Map<?, ?> grades) {
            return grade == null ? null : grades.get(grade.trim());
        }
        return null;
    }

    private void collectImageBytes(Object value, List<byte[]> sink) {
        if (!(value instanceof Map<?, ?> map) || !(map.get("images") instanceof List<?> images)) {
            return;
        }
        for (Object item : images) {
            if (!(item instanceof Map<?, ?> image) || !(image.get("key") instanceof String key)
                || key.isBlank()) {
                continue;
            }
            byte[] bytes = storageService.readByKey(key);
            if (bytes == null || bytes.length == 0) {
                // 快照里声明了该页却读不到：可能是 OSS 瞬时故障，抛出让 Worker 重试，
                // 避免把缺失目录页的成稿静默归档并 ACK。
                throw new IllegalStateException("目录图片读取失败: " + key);
            }
            sink.add(bytes);
        }
    }

    private static DocPdfService.TemplateSnapshot parseSnapshot(String json) {
        if (isBlank(json)) {
            throw new IllegalStateException("文书模板快照缺失");
        }
        try {
            DocPdfService.TemplateSnapshot snapshot = DocPdfService.parseSnapshot(json);
            if (snapshot == null) {
                throw new IllegalStateException("文书模板快照缺失");
            }
            return snapshot;
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("文书模板快照解析失败", e);
        }
    }

    private Map<String, Object> parseFieldData(String json) {
        if (isBlank(json)) {
            return Map.of();
        }
        try {
            return objectMapper.readValue(json, Map.class);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("文书字段快照解析失败", e);
        }
    }

    private Map<String, Object> parseRegionVars(String json) {
        if (isBlank(json)) {
            return Map.of();
        }
        try {
            return objectMapper.readValue(json, Map.class);
        } catch (JsonProcessingException e) {
            log.warn("地区变量快照解析失败，按空处理: {}", e.getMessage());
            return Map.of();
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
