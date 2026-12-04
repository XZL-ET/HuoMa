package com.bookstore.qrcode.service;

import com.bookstore.qrcode.dto.DocSchema;
import com.bookstore.qrcode.entity.DocTemplate;
import com.bookstore.qrcode.repository.DocRegionConfigRepository;
import com.bookstore.qrcode.repository.DocTemplateRepository;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * 文书模板管理服务：列表/读取/创建/更新/删除。
 *
 * <p>创建与更新时先经 {@link DocSchemaParser} 解析并校验，再把补齐默认值后的 schema
 * 序列化回写（规范化）；空名称/标题直接拒绝。被地区配置引用的模板禁止删除。
 * 三类写操作均记审计日志（{@code targetType=doc_template}）。
 */
@Service
public class DocTemplateService {

    private final DocTemplateRepository templateRepo;
    private final DocRegionConfigRepository regionConfigRepo;
    private final DocSchemaParser schemaParser;
    private final OperationLogService operationLogService;
    private final ObjectMapper objectMapper;

    /**
     * Spring 注入构造器：{@link DocSchemaParser} 目前不是容器 Bean
     * （Task 2 以普通类交付），这里用共享的 ObjectMapper 构建一份。
     */
    @Autowired
    public DocTemplateService(DocTemplateRepository templateRepo,
                              DocRegionConfigRepository regionConfigRepo,
                              OperationLogService operationLogService,
                              ObjectMapper objectMapper) {
        this(templateRepo, regionConfigRepo, new DocSchemaParser(objectMapper), operationLogService, objectMapper);
    }

    /** 测试用构造器：可注入真实或 mock 的 parser。 */
    DocTemplateService(DocTemplateRepository templateRepo,
                       DocRegionConfigRepository regionConfigRepo,
                       DocSchemaParser schemaParser,
                       OperationLogService operationLogService,
                       ObjectMapper objectMapper) {
        this.templateRepo = templateRepo;
        this.regionConfigRepo = regionConfigRepo;
        this.schemaParser = schemaParser;
        this.operationLogService = operationLogService;
        this.objectMapper = objectMapper;
    }

    /** 全部模板，按名称升序。 */
    public List<DocTemplate> listAll() {
        return templateRepo.findAllByOrderByNameAsc();
    }

    /** 按 id 取模板；不存在抛 {@link IllegalArgumentException}。 */
    public DocTemplate get(Long id) {
        return templateRepo.findById(id)
            .orElseThrow(() -> new IllegalArgumentException("文书模板不存在: " + id));
    }

    @Transactional
    public DocTemplate create(String name, String description, String title, String subtitle,
                              String cardTitle, String cardDesc, String cardPicUrl,
                              String schemaJson, String footerText, String operator) {
        String normalizedName = requireText(name, "模板名称不能为空");
        String normalizedTitle = requireText(title, "文书标题不能为空");
        if (templateRepo.findByName(normalizedName).isPresent()) {
            throw new IllegalArgumentException("模板名已存在: " + normalizedName);
        }
        String normalizedSchema = normalizeSchema(schemaJson);

        DocTemplate template = DocTemplate.builder()
            .name(normalizedName)
            .description(trimToNull(description))
            .title(normalizedTitle)
            .subtitle(trimToNull(subtitle))
            .cardTitle(trimToNull(cardTitle))
            .cardDesc(trimToNull(cardDesc))
            .cardPicUrl(trimToNull(cardPicUrl))
            .schemaJson(normalizedSchema)
            .footerText(trimToNull(footerText))
            .build();

        DocTemplate saved = templateRepo.save(template);
        operationLogService.log(operator, "create", "doc_template", String.valueOf(saved.getId()),
            "创建文书模板「" + normalizedName + "」");
        return saved;
    }

    @Transactional
    public DocTemplate update(Long id, String name, String description, String title, String subtitle,
                              String cardTitle, String cardDesc, String cardPicUrl,
                              String schemaJson, String footerText, String operator) {
        DocTemplate template = get(id);
        String normalizedName = requireText(name, "模板名称不能为空");
        String normalizedTitle = requireText(title, "文书标题不能为空");
        if (templateRepo.existsByNameAndIdNot(normalizedName, id)) {
            throw new IllegalArgumentException("模板名已存在: " + normalizedName);
        }
        String normalizedSchema = normalizeSchema(schemaJson);

        template.setName(normalizedName);
        template.setDescription(trimToNull(description));
        template.setTitle(normalizedTitle);
        template.setSubtitle(trimToNull(subtitle));
        template.setCardTitle(trimToNull(cardTitle));
        template.setCardDesc(trimToNull(cardDesc));
        template.setCardPicUrl(trimToNull(cardPicUrl));
        template.setSchemaJson(normalizedSchema);
        template.setFooterText(trimToNull(footerText));

        DocTemplate saved = templateRepo.save(template);
        operationLogService.log(operator, "update", "doc_template", String.valueOf(id),
            "更新文书模板「" + normalizedName + "」");
        return saved;
    }

    @Transactional
    public void delete(Long id, String operator) {
        DocTemplate template = get(id);
        if (regionConfigRepo.existsByTemplateId(id)) {
            throw new IllegalArgumentException("模板已被地区配置引用，不能删除");
        }
        templateRepo.delete(template);
        operationLogService.log(operator, "delete", "doc_template", String.valueOf(id),
            "删除文书模板「" + template.getName() + "」");
    }

    /** 解析 + 校验 + 回写规范化的 schema JSON。 */
    private String normalizeSchema(String schemaJson) {
        if (schemaJson == null || schemaJson.isBlank()) {
            throw new IllegalArgumentException("模板内容不能为空");
        }
        DocSchema schema = schemaParser.parse(schemaJson);
        schemaParser.validate(schema);
        try {
            return objectMapper.writeValueAsString(schema);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("模板序列化失败", e);
        }
    }

    private static String requireText(String value, String message) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(message);
        }
        return value.trim();
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
