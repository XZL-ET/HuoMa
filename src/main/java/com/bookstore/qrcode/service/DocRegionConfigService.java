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

import java.util.ArrayList;
import java.util.Arrays;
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

    /** 加好友欢迎语最大字数。 */
    public static final int WELCOME_TEXT_MAX = 500;

    private static final String TARGET_TYPE = "doc_region";

    private final DocRegionConfigRepository regionRepo;
    private final DocTemplateRepository templateRepo;
    private final DocSchemaParser schemaParser;
    private final DocDocumentStorageService storageService;
    private final DocCatalogImageConverter catalogImageConverter;
    private final OperationLogService operationLogService;
    private final ObjectMapper objectMapper;
    private final SchoolSelectionService schoolSelectionService;

    /**
     * 保存表单：地区、模板、启用开关、加好友欢迎语与本次提交的文本/电话变量。
     * {@code welcomeText} 为空表示沿用现有欢迎语继承链；{@code textVars} 只覆盖模板声明的
     * TEXT/PHONE 变量，文件变量走 upload。
     */
    public record SaveForm(String regionCity, String regionDistrict, Long templateId,
                           Boolean enabled, String welcomeText, Map<String, String> textVars) {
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
        config.setWelcomeText(normalizeWelcome(form.welcomeText()));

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
        config.setWelcomeText(normalizeWelcome(form.welcomeText()));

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
     * 上传目录文件：1 个 PDF 自动转逐页 PNG，或 1..N 张 JPG/PNG 直接存；两者不可混合。
     * 变量写 {@code {url,key,images:[{url,key}...]}}，PDF 上传时 {@code url} 为 PDF、图片上传时为首张图片。
     * 按年级区分（{@code byGrade}）时写入 {@code {grades:{年级:{...}}}}，年级须在该地区候选或已存年级内。
     * 全部校验在转换/存储之前完成，转换失败不落库、不留半成品链接；旧对象不删除。
     */
    @Transactional
    public DocRegionConfig uploadVariable(Long id, String key, String grade, MultipartFile[] files,
                                          String operator) {
        DocRegionConfig config = get(id);
        DocSchema.Variable variable = variablesOf(config.getTemplateId()).stream()
            .filter(v -> v.key() != null && v.key().equals(key))
            .findFirst()
            .orElseThrow(() -> new IllegalArgumentException("模板未声明该变量: " + key));
        if (!DocSchema.KIND_FILE.equals(variable.kind())) {
            throw new IllegalArgumentException("变量「" + key + "」不是文件类型");
        }

        List<MultipartFile> selected = files == null ? List.of()
            : Arrays.stream(files).filter(f -> f != null && !f.isEmpty()).toList();
        if (selected.isEmpty()) {
            throw new IllegalArgumentException("请选择要上传的目录文件");
        }
        int pdfCount = 0;
        int imageCount = 0;
        long total = 0;
        for (MultipartFile f : selected) {
            String ext = extensionOf(f.getOriginalFilename());
            if (!Set.of("pdf", "png", "jpg", "jpeg").contains(ext)) {
                throw new IllegalArgumentException("目录文件必须是 PDF 或 JPG/PNG 图片");
            }
            if ("pdf".equals(ext)) {
                pdfCount++;
            } else {
                imageCount++;
            }
            total += f.getSize();
        }
        if (pdfCount > 0 && imageCount > 0) {
            throw new IllegalArgumentException("目录文件不能同时包含 PDF 和图片");
        }
        if (pdfCount > 1) {
            throw new IllegalArgumentException("一次只能上传一个 PDF 文件");
        }
        if (imageCount > DocCatalogImageConverter.MAX_PAGES) {
            throw new IllegalArgumentException("目录页数过多（最多 30 页），请拆分后上传");
        }
        if (total > MAX_CATALOG_BYTES) {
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
            storedGrades(variables.get(key)).keySet().forEach(g -> allowed.add(String.valueOf(g)));
            if (!allowed.contains(gradeKey)) {
                throw new IllegalArgumentException("年级不在该地区可选范围: " + gradeKey);
            }
        }

        FileStorageService.StoredFile primary;
        List<FileStorageService.StoredFile> pages = new ArrayList<>();
        if (pdfCount == 1) {
            byte[] pdf = bytesOf(selected.get(0));
            List<byte[]> pngPages = catalogImageConverter.convert(pdf);
            primary = storageService.storeCatalog(pdf);
            for (byte[] png : pngPages) {
                pages.add(storageService.storeCatalogImage(png, "png"));
            }
        } else {
            for (MultipartFile f : selected) {
                pages.add(storageService.storeCatalogImage(bytesOf(f),
                    extensionOf(f.getOriginalFilename())));
            }
            primary = pages.get(0);
        }
        List<Map<String, String>> images = pages.stream()
            .map(s -> Map.of("url", s.url(), "key", s.key()))
            .toList();

        Map<String, Object> value = new LinkedHashMap<>();
        value.put("url", primary.url());
        value.put("key", primary.key());
        value.put("images", images);
        if (gradeKey != null) {
            Map<String, Object> grades = new LinkedHashMap<>(storedGrades(variables.get(key)));
            grades.put(gradeKey, value);
            variables.put(key, Map.of("grades", grades));
        } else {
            variables.put(key, value);
        }
        config.setVariables(writeVariables(variables));

        DocRegionConfig saved = regionRepo.save(config);
        operationLogService.log(operator, "upload", TARGET_TYPE, String.valueOf(id),
            "上传目录文件「" + variable.label() + "」" + (gradeKey == null ? "" : "（" + gradeKey + "）"));
        return saved;
    }

    private static String extensionOf(String filename) {
        if (filename == null) {
            return "";
        }
        int dot = filename.lastIndexOf('.');
        return dot < 0 ? "" : filename.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    private static byte[] bytesOf(MultipartFile file) {
        try {
            return file.getBytes();
        } catch (java.io.IOException e) {
            throw new IllegalArgumentException("读取上传文件失败，请重试", e);
        }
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

    /** 欢迎语去首尾空白；空白视为未配置；超过 500 字拒绝。 */
    private static String normalizeWelcome(String text) {
        if (text == null) {
            return null;
        }
        String trimmed = text.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        if (trimmed.length() > WELCOME_TEXT_MAX) {
            throw new IllegalArgumentException("欢迎语不能超过 " + WELCOME_TEXT_MAX + " 字");
        }
        return trimmed;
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
