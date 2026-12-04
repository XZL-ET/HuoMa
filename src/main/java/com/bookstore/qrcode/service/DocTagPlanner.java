package com.bookstore.qrcode.service;

import com.bookstore.qrcode.dto.DocSchema;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 按文书模板 schema 与提交字段答案规划企微标签写入清单。
 *
 * <p>输入是提交时存档的 {@link DocSchema} 与字段答案。标签字段来自
 * {@link DocSchema#tagSpecs()}（已包含年级/班级的默认组与模板勾选的标签字段），
 * 逐个读取对应的字段值并转换为 ({@code name}, {@code groupKeyword}) 标签项：</p>
 * <ul>
 *   <li>学校名非空时总是打「学校」或「学校-{市州}」组；</li>
 *   <li>字符串字段 trim 后取值；多选（List）逐项取值；</li>
 *   <li>空白值或超过 100 字符的值跳过（企微标签名长度限制）；</li>
 *   <li>按（名称 + 组）去重，并保持声明顺序。</li>
 * </ul>
 *
 * <p>本类无外部依赖、无状态，可直接在服务层实例化复用。</p>
 *
 * @author Bookstore Dev
 * @since 2026-12-04
 */
public class DocTagPlanner {

    /** 企微标签名最大长度。 */
    private static final int MAX_TAG_NAME_LENGTH = 100;

    /** 一条待打标签项：标签名 + 企微标签组关键词。 */
    public record TagAssignment(String name, String groupKeyword) {
    }

    /**
     * 规划本次文书提交需要回写的标签。
     *
     * @param schema     提交时的模板 schema（来自 template_snapshot）
     * @param fieldData  提交时的字段答案
     * @param schoolName 事件中携带的学校名，可为空
     * @param regionCity 市州名，用于拼「学校-{市州}」组名；为空则归入「学校」组
     * @return 去重后的标签项，顺序为先学校、再按 schema 声明顺序
     */
    public List<TagAssignment> plan(DocSchema schema, Map<String, Object> fieldData,
                                    String schoolName, String regionCity) {
        Set<TagAssignment> assignments = new LinkedHashSet<>();

        if (schoolName != null && !schoolName.isBlank()) {
            String group = (regionCity != null && !regionCity.isBlank())
                ? "学校-" + regionCity : "学校";
            assignments.add(new TagAssignment(schoolName.trim(), group));
        }

        if (schema == null || fieldData == null) {
            return new ArrayList<>(assignments);
        }

        for (DocSchema.TagSpec spec : schema.tagSpecs()) {
            Object raw = fieldData.get(spec.fieldName());
            if (raw == null) {
                continue;
            }
            if (raw instanceof List<?> values) {
                for (Object item : values) {
                    addIfValid(assignments, item, spec.group());
                }
            } else {
                addIfValid(assignments, raw, spec.group());
            }
        }
        return new ArrayList<>(assignments);
    }

    private static void addIfValid(Set<TagAssignment> assignments, Object raw, String group) {
        if (raw == null) {
            return;
        }
        String name = String.valueOf(raw).trim();
        if (name.isEmpty() || name.length() > MAX_TAG_NAME_LENGTH) {
            return;
        }
        assignments.add(new TagAssignment(name, group));
    }
}
