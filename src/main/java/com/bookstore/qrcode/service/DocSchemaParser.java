package com.bookstore.qrcode.service;

import com.bookstore.qrcode.dto.DocSchema;
import com.bookstore.qrcode.dto.DocSchema.Block;
import com.bookstore.qrcode.dto.DocSchema.Section;
import com.bookstore.qrcode.dto.DocSchema.TagRule;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 文书模板 schema 的解析与校验。
 *
 * <p>校验失败一律抛 {@link IllegalArgumentException}，消息为中文；模板 JSON 中未知字段会被拒绝
 * （{@code FAIL_ON_UNKNOWN_PROPERTIES=true}）。解析时补默认值：{@code required=false}、
 * {@code date.mode=auto}、{@code field.maxLength=200}。
 *
 * <p>作为容器 Bean 供 {@link DocTemplateService}、地区配置与后续提交/PDF 任务注入，
 * 内部持有一份开启严格反序列化的 {@link ObjectMapper} 副本。
 */
@Service
public class DocSchemaParser {

    private static final Set<String> TYPES = Set.of(
        "paragraph", "regionText", "field", "readonly", "link", "consent", "signature", "date");

    private static final Set<String> INPUTS = Set.of(
        "standard", "text", "phone", "select", "multiselect", "date");

    private static final Set<String> STANDARD_NAMES = Set.of("school", "grade", "class");

    private static final Set<String> READONLY_SOURCES = Set.of(
        "school_supervision_phone", "bureau_supervision_phone");

    private static final int MAX_LENGTH_DEFAULT = 200;
    private static final int MAX_LENGTH_MIN = 1;
    private static final int MAX_LENGTH_MAX = 500;

    private final ObjectMapper mapper;

    public DocSchemaParser(ObjectMapper objectMapper) {
        this.mapper = objectMapper.copy()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, true);
    }

    /** 解析模板 JSON；拒绝未知属性，并补齐默认值。 */
    public DocSchema parse(String json) {
        try {
            DocSchema parsed = mapper.readValue(json, DocSchema.class);
            return defaults(parsed);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("模板 JSON 解析失败: " + e.getOriginalMessage(), e);
        }
    }

    /** 对缺失项补默认：required=false、date.mode=auto、field.maxLength=200。返回新实例。 */
    public static DocSchema defaults(DocSchema schema) {
        if (schema == null || schema.sections() == null) {
            return schema;
        }
        List<Section> sections = new ArrayList<>();
        for (Section section : schema.sections()) {
            if (section == null) {
                sections.add(null);
                continue;
            }
            List<Block> blocks = new ArrayList<>();
            if (section.blocks() != null) {
                for (Block block : section.blocks()) {
                    blocks.add(defaults(block));
                }
            }
            sections.add(new Section(section.title(), blocks));
        }
        return new DocSchema(sections);
    }

    private static Block defaults(Block block) {
        if (block == null) {
            return null;
        }
        Boolean required = block.required() != null ? block.required() : Boolean.FALSE;
        String mode = block.mode();
        if (mode == null && "date".equals(block.type())) {
            mode = "auto";
        }
        Integer maxLength = block.maxLength();
        if (maxLength == null && "field".equals(block.type())) {
            maxLength = MAX_LENGTH_DEFAULT;
        }
        return new Block(block.type(), block.name(), block.label(), block.input(), required,
            block.options(), block.placeholder(), maxLength, block.tag(), block.key(),
            block.source(), block.text(), mode, block.byGrade(), block.fullWidth());
    }

    /** 校验模板结构；失败抛 IllegalArgumentException（中文消息）。 */
    public void validate(DocSchema schema) {
        if (schema == null || schema.sections() == null || schema.sections().isEmpty()) {
            throw new IllegalArgumentException("模板至少需要一个分节");
        }
        Set<String> fieldNames = new LinkedHashSet<>();
        Set<String> varKeys = new LinkedHashSet<>();
        int signatureCount = 0;
        boolean hasStudentNameText = false;
        boolean hasByGradeLink = false;
        boolean hasRequiredStandardGrade = false;

        for (int s = 0; s < schema.sections().size(); s++) {
            Section section = schema.sections().get(s);
            int sectionNo = s + 1;
            if (section == null) {
                throw new IllegalArgumentException("第" + sectionNo + "节为空");
            }
            if (isBlank(section.title())) {
                throw new IllegalArgumentException("第" + sectionNo + "节缺少标题");
            }
            if (section.blocks() == null || section.blocks().isEmpty()) {
                throw new IllegalArgumentException("第" + sectionNo + "节「" + section.title() + "」没有内容块");
            }

            for (int b = 0; b < section.blocks().size(); b++) {
                Block block = section.blocks().get(b);
                String where = "第" + sectionNo + "节第" + (b + 1) + "块";
                String type = block == null ? null : block.type();
                if (type == null || !TYPES.contains(type)) {
                    throw new IllegalArgumentException(where + "类型不合法: " + type);
                }
                if (block.byGrade() && !"link".equals(type)) {
                    throw new IllegalArgumentException(where + "只有文件链接块支持按年级");
                }
                if (block.fullWidth() && !"field".equals(type)) {
                    throw new IllegalArgumentException(where + "只有字段块支持整行（fullWidth）");
                }

                switch (type) {
                    case "field" -> {
                        if (isBlank(block.name())) {
                            throw new IllegalArgumentException(where + "字段块缺少 name");
                        }
                        if (!fieldNames.add(block.name())) {
                            throw new IllegalArgumentException("字段名重复: " + block.name());
                        }
                        validateFieldInput(block, where);
                        if (block.maxLength() != null
                            && (block.maxLength() < MAX_LENGTH_MIN || block.maxLength() > MAX_LENGTH_MAX)) {
                            throw new IllegalArgumentException(
                                "字段「" + block.name() + "」的 maxLength 必须在 " + MAX_LENGTH_MIN + "-" + MAX_LENGTH_MAX + " 之间");
                        }
                        if ("studentName".equals(block.name()) && "text".equals(block.input())) {
                            hasStudentNameText = true;
                        }
                        if ("grade".equals(block.name()) && "standard".equals(block.input())
                            && Boolean.TRUE.equals(block.required())) {
                            hasRequiredStandardGrade = true;
                        }
                        validateTag(block);
                    }
                    case "regionText", "link" -> {
                        if (isBlank(block.key())) {
                            throw new IllegalArgumentException(where + "缺少 key");
                        }
                        if (!varKeys.add(block.key())) {
                            throw new IllegalArgumentException("地区变量 key 重复: " + block.key());
                        }
                        if ("link".equals(type) && block.byGrade()) {
                            hasByGradeLink = true;
                        }
                    }
                    case "readonly" -> {
                        if (block.source() == null || !READONLY_SOURCES.contains(block.source())) {
                            throw new IllegalArgumentException(
                                where + "只读块 source 只能是 school_supervision_phone 或 bureau_supervision_phone");
                        }
                    }
                    case "consent" -> {
                        if (Boolean.TRUE.equals(block.required()) && isBlank(block.text())) {
                            throw new IllegalArgumentException(where + "同意块勾选必填时必须填写同意文案");
                        }
                    }
                    case "signature" -> signatureCount++;
                    case "date" -> {
                        if (block.mode() != null && !"auto".equals(block.mode()) && !"input".equals(block.mode())) {
                            throw new IllegalArgumentException(where + "日期块 mode 只能是 auto 或 input");
                        }
                    }
                    default -> {
                        // paragraph：固定段落，无额外校验
                    }
                }
            }
        }

        if (signatureCount > 1) {
            throw new IllegalArgumentException("模板最多只能有一个签字块，当前有 " + signatureCount + " 个");
        }
        if (!hasStudentNameText) {
            throw new IllegalArgumentException("模板缺少学生姓名文本字段 studentName（input=text）");
        }
        if (hasByGradeLink && !hasRequiredStandardGrade) {
            throw new IllegalArgumentException(
                "按年级的文件链接需要必填的标准年级字段（name=grade, input=standard, required=true）");
        }
    }

    private static void validateFieldInput(Block block, String where) {
        if (block.input() == null || !INPUTS.contains(block.input())) {
            throw new IllegalArgumentException("字段「" + block.name() + "」的 input 不合法: " + block.input());
        }
        if ("standard".equals(block.input()) && !STANDARD_NAMES.contains(block.name())) {
            throw new IllegalArgumentException(
                "标准字段名只能是 school/grade/class，实际为: " + block.name());
        }
        if (("select".equals(block.input()) || "multiselect".equals(block.input()))
            && (block.options() == null || block.options().isEmpty())) {
            throw new IllegalArgumentException("字段「" + block.name() + "」为选择类型，必须提供 options");
        }
    }

    private static void validateTag(Block block) {
        TagRule tag = block.tag();
        boolean enabled = tag != null && tag.enabled() != null
            ? tag.enabled()
            : ("grade".equals(block.name()) || "class".equals(block.name()));
        if (!enabled) {
            return;
        }
        boolean defaultGroup = "grade".equals(block.name()) || "class".equals(block.name());
        if (!defaultGroup && (tag == null || isBlank(tag.group()))) {
            throw new IllegalArgumentException("字段「" + block.name() + "」启用标签回写但标签组名为空");
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
