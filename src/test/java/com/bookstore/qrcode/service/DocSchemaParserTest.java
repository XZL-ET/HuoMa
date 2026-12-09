package com.bookstore.qrcode.service;

import com.bookstore.qrcode.dto.DocSchema;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

class DocSchemaParserTest {
    private final DocSchemaParser parser = new DocSchemaParser(new ObjectMapper());

    private static final String VALID = """
      {"sections":[
        {"title":"一、基本信息","blocks":[
          {"type":"field","name":"grade","label":"年级","input":"standard","required":true},
          {"type":"field","name":"class","label":"班级","input":"standard","required":true},
          {"type":"field","name":"studentName","label":"学生姓名","input":"text","required":true},
          {"type":"field","name":"relation","label":"关系","input":"select","options":["父亲","母亲"]}
        ]},
        {"title":"二、政策","blocks":[
          {"type":"regionText","key":"policy_text","label":"政策正文"},
          {"type":"readonly","label":"教育局监督电话","source":"bureau_supervision_phone"},
          {"type":"link","key":"directory_pdf","label":"点击查看教辅目录"},
          {"type":"consent","text":"我已阅读并同意","required":true},
          {"type":"signature","label":"家长确认签字","required":true}
        ]}
      ]}
      """;

    @Test void 解析合法模板并推导变量与默认标签() {
        DocSchema s = parser.parse(VALID);
        parser.validate(s);
        assertThat(s.variables()).extracting(DocSchema.Variable::key)
            .containsExactly("policy_text", "bureau_supervision_phone", "directory_pdf");
        assertThat(s.variables()).extracting(DocSchema.Variable::kind)
            .containsExactly("TEXT", "PHONE", "FILE");
        assertThat(s.tagSpecs()).extracting(DocSchema.TagSpec::fieldName, DocSchema.TagSpec::group)
            .containsExactly(tuple("grade", "年级"), tuple("class", "班级"));
    }

    @Test void grade显式关闭标签则不回写() {
        DocSchema s = parser.parse(VALID.replace(
            "{\"type\":\"field\",\"name\":\"grade\"",
            "{\"type\":\"field\",\"tag\":{\"enabled\":false},\"name\":\"grade\""));
        assertThat(s.tagSpecs()).extracting(DocSchema.TagSpec::fieldName).doesNotContain("grade");
    }

    @Test void 字段名重复被拒() {
        DocSchema s = parser.parse(VALID.replace("\"relation\"", "\"studentName\""));
        assertThatThrownBy(() -> parser.validate(s))
            .hasMessageContaining("字段名重复");
    }

    @Test void 缺少studentName被拒() {
        DocSchema s = parser.parse(VALID.replace("\"studentName\"", "\"studentNo\""));
        assertThatThrownBy(() -> parser.validate(s))
            .hasMessageContaining("studentName");
    }

    @Test void 启用标签但组名为空被拒() {
        DocSchema s = parser.parse(VALID.replace(
            "{\"type\":\"field\",\"name\":\"relation\"",
            "{\"type\":\"field\",\"tag\":{\"enabled\":true},\"name\":\"relation\""));
        assertThatThrownBy(() -> parser.validate(s)).hasMessageContaining("标签组名");
    }

    @Test void 多个签字块被拒() {
        String two = """
          {"sections":[{"title":"x","blocks":[
            {"type":"field","name":"studentName","label":"学生","input":"text"},
            {"type":"signature","label":"签字一"},
            {"type":"signature","label":"签字二"}]}]}
          """;
        assertThatThrownBy(() -> parser.validate(parser.parse(two)))
            .hasMessageContaining("签字块");
    }

    @Test void 用户日期块生成隐式键() {
        DocSchema s = parser.parse("""
          {"sections":[{"title":"x","blocks":[
            {"type":"field","name":"studentName","label":"学生","input":"text"},
            {"type":"date","label":"签字日期","mode":"input"}]}]}
          """);
        parser.validate(s);
        assertThat(s.dateKey(0, 1)).isEqualTo("date:0:1");
    }

    @Test
    @DisplayName("按年级链接：需要必填的标准年级字段")
    void 按年级链接需要必填年级字段() {
        String json = """
          {"sections":[{"title":"一","blocks":[
            {"type":"field","name":"studentName","label":"学生姓名","input":"text","required":true},
            {"type":"link","key":"directory_pdf","label":"目录","byGrade":true}
          ]}]}
          """;
        assertThatThrownBy(() -> parser.validate(parser.parse(json)))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("必填的标准年级字段");
    }

    @Test
    @DisplayName("按年级只允许在文件链接块上")
    void 按年级只允许在链接块() {
        String json = """
          {"sections":[{"title":"一","blocks":[
            {"type":"field","name":"studentName","label":"学生姓名","input":"text","required":true},
            {"type":"field","name":"grade","label":"年级","input":"standard","required":true},
            {"type":"paragraph","text":"x","byGrade":true}
          ]}]}
          """;
        assertThatThrownBy(() -> parser.validate(parser.parse(json)))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("只有文件链接块");
    }

    @Test
    @DisplayName("按年级链接合法并可推导 Variable.byGrade")
    void 按年级链接合法() {
        String json = """
          {"sections":[{"title":"一","blocks":[
            {"type":"field","name":"grade","label":"年级","input":"standard","required":true},
            {"type":"field","name":"studentName","label":"学生姓名","input":"text","required":true},
            {"type":"link","key":"directory_pdf","label":"目录","byGrade":true}
          ]}]}
          """;
        DocSchema schema = parser.parse(json);
        parser.validate(schema);
        assertThat(schema.variables())
            .extracting(DocSchema.Variable::key, DocSchema.Variable::kind, DocSchema.Variable::byGrade)
            .containsExactly(tuple("directory_pdf", DocSchema.KIND_FILE, true));
    }
}
