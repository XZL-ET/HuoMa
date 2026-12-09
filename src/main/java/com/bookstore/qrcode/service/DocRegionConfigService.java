package com.bookstore.qrcode.service;

import com.bookstore.qrcode.dto.DocSchema;
import com.bookstore.qrcode.entity.DocRegionConfig;
import com.bookstore.qrcode.entity.DocTemplate;
import com.bookstore.qrcode.repository.DocRegionConfigRepository;
import com.bookstore.qrcode.repository.DocTemplateRepository;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 地区文书配置服务：按「市 + 区县」维护绑定的模板与变量（文本 / 教育局电话 / 目录 PDF）。
 *
 * <p>变量按模板 schema 推导（{@link DocSchema#variables()}），按 key 存放于 {@code variables} JSON：
 * 文本/电话为字符串，文件为 {@code {url,key}}。模板变更后旧 key 不删除，由后台标为「未使用变量」；
 * 文件变量只在 {@link #uploadVariable} 时替换，且旧 OSS 对象不删除（历史 PDF 仍可访问）。
 */
@Service
@RequiredArgsConstructor
public class DocRegionConfigService {

    /** 目录 PDF 上传大小上限：20MB。 */
    static final long MAX_CATALOG_BYTES = 20L * 1024 * 1024;

    private static final String TARGET_TYPE = "doc_region";

    private final DocRegionConfigRepository regionRepo;
    private final DocTemplateRepository templateRepo;
    private final DocSchemaParser schemaParser;
    private final DocDocumentStorageService storageService;
    private final OperationLogService operationLogService;
    private final ObjectMapper objectMapper;
    private final SchoolSelectionService schoolSelectionService;

    /**
     * 保存表单：地区、模板、启用开关与本次提交的文本/电话变量。
     * {@code textVars} 只覆盖模板声明的 TEXT/PHONE 变量，文件变量走 upload。
     */
    public record SaveForm(String regionCity, String regionDistrict, Long templateId,
                           Boolean enabled, Map<String, String> textVars) {
    }

    /** 查找已启用的地区配置；入参空白视为未配置。 */
    public Optional<DocRegionConfig> findEnabled(String city, String district) {
        if (isBlank(city) || isBlank(district)) {
            return Optional.empty();
        }
        return regionRepo.findByRegionCityAndRegionDistrictAndEnabledTrue(city.trim(), district.trim());
    }

    /** 全部地区配置，按市、区县升序。 */
    public List<DocRegionConfig> listAll() {
        return regionRepo.findAllByOrderByRegionCityAscRegionDistrictAsc();
    }

    /** 按 id 取配置；不存在抛 {@link IllegalArgumentException}。 */
    public DocRegionConfig get(Long id) {
        return regionRepo.findById(id)
            .orElseThrow(() -> new IllegalArgumentException("地区配置不存在: " + id));
    }

    /** 模板声明的地区变量，按声明顺序。 */
    public List<DocSchema.Variable> variablesOf(Long templateId) {
        return schemaParser.parse(template(templateId).getSchemaJson()).variables();
    }

    /** 解析配置中已存的变量 JSON；空或 null 返回空 Map。 */
    public Map<String, Object> parseVariables(DocRegionConfig config) {
        if (config == null || isBlank(config.getVariables())) {
            return new LinkedHashMap<>();
        }
        try {
            Map<String, Object> parsed = objectMapper.readValue(
                config.getVariables(), new TypeReference<LinkedHashMap<String, Object>>() {});
            return parsed != null ? parsed : new LinkedHashMap<>();
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("地区变量 JSON 解析失败: " + e.getOriginalMessage(), e);
        }
    }

    @Transactional
    public DocRegionConfig create(SaveForm form, String operator) {
        String city = requireText(form.regionCity(), "城市不能为空");
        String district = requireText(form.regionDistrict(), "区县不能为空");
        DocTemplate template = template(form.templateId());
        if (regionRepo.existsByRegionCityAndRegionDistrictAndIdNot(city, district, -1L)) {
            throw new IllegalArgumentException("该城市/区县已存在地区配置: " + city + "/" + district);
        }

        DocRegionConfig config = DocRegionConfig.builder()
            .regionCity(city)
            .regionDistrict(district)
            .templateId(template.getId())
            .enabled(form.enabled() == null ? Boolean.TRUE : form.enabled())
            .build();
        config.setVariables(writeVariables(applyTextVars(new LinkedHashMap<>(), form.textVars(), template)));

        DocRegionConfig saved = regionRepo.save(config);
        operationLogService.log(operator, "create", TARGET_TYPE, String.valueOf(saved.getId()),
            "创建地区文书配置「" + city + "/" + district + "」");
        return saved;
    }

    @Transactional
    public DocRegionConfig update(Long id, SaveForm form, String operator) {
        DocRegionConfig config = get(id);
        String city = requireText(form.regionCity(), "城市不能为空");
        String district = requireText(form.regionDistrict(), "区县不能为空");
        DocTemplate template = template(form.templateId());
        if (regionRepo.existsByRegionCityAndRegionDistrictAndIdNot(city, district, id)) {
            throw new IllegalArgumentException("该城市/区县已存在地区配置: " + city + "/" + district);
        }

        // 以现有变量为底：未在本次表单出现的旧 key 原样保留（「未使用变量」）。
        Map<String, Object> variables = new LinkedHashMap<>(parseVariables(config));
        applyTextVars(variables, form.textVars(), template);

        config.setRegionCity(city);
        config.setRegionDistrict(district);
        config.setTemplateId(template.getId());
        if (form.enabled() != null) {
            config.setEnabled(form.enabled());
        }
        config.setVariables(writeVariables(variables));

        DocRegionConfig saved = regionRepo.save(config);
        operationLogService.log(operator, "update", TARGET_TYPE, String.valueOf(id),
            "更新地区文书配置「" + city + "/" + district + "」");
        return saved;
    }

    @Transactional
    public void delete(Long id, String operator) {
        DocRegionConfig config = get(id);
        regionRepo.delete(config);
        operationLogService.log(operator, "delete", TARGET_TYPE, String.valueOf(id),
            "删除地区文书配置「" + config.getRegionCity() + "/" + config.getRegionDistrict() + "」");
    }

    /**
     * 上传目录 PDF：仅接受模板声明的 FILE 变量、pdf 扩展名、≤20MB，存 OSS 后写回 {@code {url,key}}。
     * 按年级区分的链接（{@code byGrade}）写入 {@code {grades:{年级:{url,key}}}}，年级须在该地区候选或已存年级内。
     * 旧对象不删除，历史 PDF 仍可访问。
     */
    @Transactional
    public DocRegionConfig uploadVariable(Long id, String key, String grade, MultipartFile file,
                                          String operator) {
        DocRegionConfig config = get(id);
        DocSchema.Variable variable = variablesOf(config.getTemplateId()).stream()
            .filter(v -> v.key() != null && v.key().equals(key))
            .findFirst()
            .orElseThrow(() -> new IllegalArgumentException("模板未声明该变量: " + key));
        if (!DocSchema.KIND_FILE.equals(variable.kind())) {
            throw new IllegalArgumentException("变量「" + key + "」不是文件类型");
        }
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("请选择要上传的 PDF 文件");
        }
        String filename = file.getOriginalFilename();
        if (filename == null || !filename.toLowerCase(Locale.ROOT).endsWith(".pdf")) {
            throw new IllegalArgumentException("目录文件必须是 PDF");
        }
        if (file.getSize() > MAX_CATALOG_BYTES) {
            throw new IllegalArgumentException("目录文件不能超过 20MB");
        }

        Map<String, Object> variables = new LinkedHashMap<>(parseVariables(config));
        String gradeKey = null;
        if (variable.byGrade()) {
            gradeKey = grade == null ? null : grade.trim();
            if (gradeKey == null || gradeKey.isEmpty()) {
                throw new IllegalArgumentException("请选择年级");
            }
            Set<String> allowed = new LinkedHashSet<>(schoolSelectionService.listGradesForRegion(
                config.getRegionCity(), config.getRegionDistrict()));
            Map<String, Object> storedGrades = storedGrades(variables.get(key));
            storedGrades.keySet().forEach(g -> allowed.add(String.valueOf(g)));
            if (!allowed.contains(gradeKey)) {
                throw new IllegalArgumentException("年级不在该地区可选范围: " + gradeKey);
            }
        }

        FileStorageService.StoredFile stored = storageService.storeCatalog(file);
        if (gradeKey != null) {
            Map<String, Object> grades = new LinkedHashMap<>(storedGrades(variables.get(key)));
            grades.put(gradeKey, Map.of("url", stored.url(), "key", stored.key()));
            variables.put(key, Map.of("grades", grades));
        } else {
            variables.put(key, Map.of("url", stored.url(), "key", stored.key()));
        }
        config.setVariables(writeVariables(variables));

        DocRegionConfig saved = regionRepo.save(config);
        operationLogService.log(operator, "upload", TARGET_TYPE, String.valueOf(id),
            "上传目录文件「" + variable.label() + "」" + (gradeKey == null ? "" : "（" + gradeKey + "）"));
        return saved;
    }

    /** 取已存的按年级映射；非 byGrade 旧值（{url,key}）或无值时返回空 Map。 */
    private static Map<String, Object> storedGrades(Object value) {
        if (value instanceof Map<?, ?> outer && outer.get("grades") instanceof Map<?, ?> grades) {
            Map<String, Object> result = new LinkedHashMap<>();
            grades.forEach((g, v) -> result.put(String.valueOf(g), v));
            return result;
        }
        return new LinkedHashMap<>();
    }

    private DocTemplate template(Long templateId) {
        if (templateId == null) {
            throw new IllegalArgumentException("请选择文书模板");
        }
        return templateRepo.findById(templateId)
            .orElseThrow(() -> new IllegalArgumentException("文书模板不存在: " + templateId));
    }

    /** 仅写入模板声明为 TEXT/PHONE 的变量，忽略未知 key（如误传文件变量）。 */
    private Map<String, Object> applyTextVars(Map<String, Object> variables, Map<String, String> textVars,
                                              DocTemplate template) {
        if (textVars == null || textVars.isEmpty()) {
            return variables;
        }
        Set<String> allowed = new LinkedHashSet<>();
        for (DocSchema.Variable v : schemaParser.parse(template.getSchemaJson()).variables()) {
            if (DocSchema.KIND_TEXT.equals(v.kind()) || DocSchema.KIND_PHONE.equals(v.kind())) {
                allowed.add(v.key());
            }
        }
        for (Map.Entry<String, String> entry : textVars.entrySet()) {
            if (entry.getKey() == null || entry.getValue() == null || !allowed.contains(entry.getKey())) {
                continue;
            }
            variables.put(entry.getKey(), entry.getValue().trim());
        }
        return variables;
    }

    private String writeVariables(Map<String, Object> variables) {
        try {
            return objectMapper.writeValueAsString(variables);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("地区变量序列化失败", e);
        }
    }

    private static String requireText(String value, String message) {
        if (isBlank(value)) {
            throw new IllegalArgumentException(message);
        }
        return value.trim();
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
