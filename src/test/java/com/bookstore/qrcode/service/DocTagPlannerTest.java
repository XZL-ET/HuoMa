package com.bookstore.qrcode.service;

import com.bookstore.qrcode.dto.DocSchema;
import com.bookstore.qrcode.service.DocTagPlanner.TagAssignment;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("DocTagPlanner 文书标签规划")
class DocTagPlannerTest {

    private final DocTagPlanner planner = new DocTagPlanner();

    @Test
    @DisplayName("年级/班级默认组与其他勾选字段按声明顺序回写")
    void 年级班级默认组与其他字段按勾选回写() {
        var plan = planner.plan(schema(), Map.of("grade", "七年级", "class", "2班", "parentName", "李四",
            "relation", List.of("父亲", "母亲")), "兰州一中", "兰州市");

        assertThat(plan).containsExactly(
            new TagAssignment("兰州一中", "学校-兰州市"),
            new TagAssignment("七年级", "年级"),
            new TagAssignment("2班", "班级"),
            new TagAssignment("父亲", "关系"),
            new TagAssignment("母亲", "关系"));
        assertThat(plan).extracting(TagAssignment::name).doesNotContain("李四");
    }

    @Test
    @DisplayName("超过100字符的标签值被跳过")
    void 超过100字符的标签值被跳过() {
        String tooLong = "甲".repeat(101);

        var plan = planner.plan(schema(), Map.of("remark", tooLong), null, null);

        assertThat(plan).isEmpty();
    }

    /**
     * grade/class 走默认组（年级/班级）；parentName 未开启标签；
     * relation 为开启标签的多选字段（组：关系）；remark 开启标签但仅用于验证超长跳过。
     */
    private static DocSchema schema() {
        return new DocSchema(List.of(
            new DocSchema.Section("基本信息", List.of(
                field("grade", "年级", "standard", List.of("七年级", "八年级"), null),
                field("class", "班级", "standard", List.of("1班", "2班"), null),
                field("parentName", "家长姓名", "text", null, null),
                field("relation", "与学生关系", "multiselect", List.of("父亲", "母亲"),
                    new DocSchema.TagRule(true, "关系")),
                field("remark", "备注", "text", null, new DocSchema.TagRule(true, "备注"))
            ))
        ));
    }

    private static DocSchema.Block field(String name, String label, String input,
                                         List<String> options, DocSchema.TagRule tag) {
        return new DocSchema.Block("field", name, label, input, false, options,
            null, null, tag, null, null, null, null, false, false);
    }
}
