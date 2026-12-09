package com.bookstore.qrcode.service;

import com.bookstore.qrcode.dto.DocSchema;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.pdfbox.cos.COSBase;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.pdmodel.graphics.PDXObject;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class DocPdfServiceTest {

    private final DocPdfService service = new DocPdfService();
    private final DocSchemaParser parser = new DocSchemaParser(new ObjectMapper());

    private static final String SCHEMA_JSON = """
      {"sections":[
        {"title":"一、学生及家长基本信息","blocks":[
          {"type":"field","name":"grade","label":"年级","input":"standard","required":true},
          {"type":"field","name":"studentName","label":"学生姓名","input":"text","required":true}
        ]},
        {"title":"二、政策知晓说明","blocks":[
          {"type":"regionText","key":"policy_text","label":"政策正文"},
          {"type":"readonly","label":"学校监督电话","source":"school_supervision_phone"},
          {"type":"readonly","label":"教育局监督电话","source":"bureau_supervision_phone"},
          {"type":"link","key":"directory_pdf","label":"点击查看教辅目录"}
        ]},
        {"title":"三、确认申请代购","blocks":[
          {"type":"paragraph","text":"本人自愿申请学校代购选定教辅。"},
          {"type":"consent","text":"我已阅读并同意上述政策说明","required":true},
          {"type":"signature","label":"家长确认签字","required":true},
          {"type":"date","label":"签字日期"}
        ]}
      ]}
      """;

    @Test
    void 生成包含标题政策字段的PDF() throws Exception {
        byte[] pdf = service.render(ctxWithName("张三"));
        try (PDDocument doc = PDDocument.load(pdf)) {
            String text = new PDFTextStripper().getText(doc);
            assertThat(text)
                .contains("学生家长自愿购买教辅材料确认书")
                .contains("张三").contains("七年级").contains("0931-12345678")
                .doesNotContain("https://example.com/catalog.pdf")
                .contains("我已阅读并同意")
                .contains("✓")
                .doesNotContain("☑");
        }
    }

    @Test
    void 用户输入被HTML转义() throws Exception {
        String text = extract(service.render(ctxWithName("<script>alert(1)</script>")));
        assertThat(text).contains("<script>alert(1)</script>");
    }

    @Test
    void 签字日期右对齐() throws Exception {
        byte[] pdf = service.render(ctxWithName("张三"));
        PositionStripper stripper = new PositionStripper();
        try (PDDocument doc = PDDocument.load(new ByteArrayInputStream(pdf))) {
            stripper.getText(doc);
        }

        assertThat(stripper.nameX).as("学生姓名行定位").isNotNull();
        assertThat(stripper.dateX).as("签字日期行定位").isNotNull();
        assertThat(stripper.dateX)
            .as("签字日期行应位于左对齐内容右侧")
            .isGreaterThan(stripper.nameX + 100);
    }

    @Test
    void 基本信息字段两列并排() throws Exception {
        DocSchema schema = parser.parse(SCHEMA_JSON);
        parser.validate(schema);

        byte[] pdf = service.render(new DocPdfService.DocPdfContext(
            "确认书", null, null, schema, Map.of("studentName", "张三"), Map.of(),
            "兰州一中", "七年级", "2班", "0931-1", null, LocalDateTime.of(2026, 12, 9, 10, 0)));

        String text = extract(pdf);
        String gradeLine = null;
        for (String line : text.split("\n")) {
            if (line.contains("年级")) {
                gradeLine = line;
                break;
            }
        }
        assertThat(gradeLine).as("年级所在行").isNotNull();
        assertThat(gradeLine).as("年级与学生姓名应在同一行并排").contains("学生姓名");
    }

    @Test
    void 无签字图时签字行右对齐() throws Exception {
        DocSchema schema = parser.parse(SCHEMA_JSON);
        parser.validate(schema);
        DocPdfService.DocPdfContext ctx = new DocPdfService.DocPdfContext(
            "确认书", null, null, schema,
            Map.of("studentName", "张三"),
            Map.of("policy_text", "x", "bureau_supervision_phone", "1"),
            "兰州一中", "七年级", "2班", "0931-1", null,
            LocalDateTime.of(2026, 12, 9, 10, 0));

        byte[] pdf = service.render(ctx);
        FirstCharXOf probe = new FirstCharXOf("家长确认签字");
        try (PDDocument doc = PDDocument.load(new ByteArrayInputStream(pdf))) {
            probe.getText(doc);
        }
        assertThat(probe.x).as("签字行首字横坐标").isNotNull();
        assertThat(probe.x).as("无签字图时签字应右对齐").isGreaterThan(300.0);
    }

    @Test
    void 追加目录图片另起新页() throws Exception {
        byte[] base = service.render(ctxWithName("张三"));
        int basePages = pageCount(base);

        byte[] merged = service.appendImages(base, List.of(pngBytes(20, 30), pngBytes(40, 40)));

        assertThat(pageCount(merged)).isEqualTo(basePages + 2);
        String text = extract(merged);
        assertThat(text)
            .contains("第 " + (basePages + 1) + " 页")
            .contains("第 " + (basePages + 2) + " 页");
    }

    @Test
    void 无目录图片时原样返回() throws Exception {
        byte[] base = service.render(ctxWithName("张三"));
        assertThat(service.appendImages(base, List.of())).isSameAs(base);
    }

    @Test
    void 整行字段独占一行不与其他字段并排() throws Exception {
        String json = """
          {"sections":[{"title":"一、学生及家长基本信息","blocks":[
            {"type":"field","name":"studentName","label":"学生姓名","input":"text","required":true},
            {"type":"field","name":"address","label":"家庭住址","input":"text","required":true,"fullWidth":true}
          ]}]}
          """;
        DocSchema schema = parser.parse(json);
        parser.validate(schema);

        byte[] pdf = service.render(new DocPdfService.DocPdfContext(
            "确认书", null, null, schema,
            Map.of("studentName", "张三", "address", "某某路1号"),
            Map.of(), "兰州一中", "二年级", "2班", "0931-1", null,
            LocalDateTime.of(2026, 12, 9, 10, 0)));

        String text = extract(pdf);
        String nameLine = lineContaining(text, "学生姓名");
        String addrLine = lineContaining(text, "家庭住址");
        assertThat(nameLine).as("学生姓名行").isNotNull();
        assertThat(addrLine).as("家庭住址行").isNotNull();
        assertThat(nameLine).as("整行字段不应与学生姓名并排").doesNotContain("家庭住址");
        assertThat(addrLine).as("整行字段不应与学生姓名并排").doesNotContain("学生姓名");
    }

    @Test
    void 附页页脚与正文页脚纵向对齐() throws Exception {
        byte[] base = service.render(ctxWithName("张三"));
        int basePages = pageCount(base);

        byte[] merged = service.appendImages(base, List.of(pngBytes(20, 30), pngBytes(40, 40)));

        double bodyFooterY = footerY(base, "第 1 页");
        double appendedFooterY = footerY(merged, "第 " + (basePages + 1) + " 页");
        assertThat(Math.abs(appendedFooterY - bodyFooterY))
            .as("附页页脚基线应与正文页脚在同一高度")
            .isLessThan(3.0);
    }

    @Test
    void 追加JPEG目录页以DCTDecode透传() throws Exception {
        byte[] base = service.render(ctxWithName("张三"));

        byte[] merged = service.appendImages(base, List.of(jpegBytes(60, 80)));

        try (PDDocument doc = PDDocument.load(new ByteArrayInputStream(merged))) {
            PDPage last = doc.getPage(doc.getNumberOfPages() - 1);
            PDResources resources = last.getResources();
            boolean dctDecode = false;
            for (COSName name : resources.getXObjectNames()) {
                PDXObject xObject = resources.getXObject(name);
                if (xObject instanceof PDImageXObject image) {
                    COSBase filter = image.getCOSObject().getDictionaryObject(COSName.FILTER);
                    if (COSName.DCT_DECODE.equals(filter)) {
                        dctDecode = true;
                    }
                }
            }
            assertThat(dctDecode)
                .as("JPEG 应以 DCTDecode 原样嵌入，而非无损重编码")
                .isTrue();
        }
    }

    private DocPdfService.DocPdfContext ctxWithName(String studentName) throws IOException {
        DocSchema schema = parser.parse(SCHEMA_JSON);
        parser.validate(schema);
        return new DocPdfService.DocPdfContext(
            "学生家长自愿购买教辅材料确认书",
            "（2026 年秋季学期）",
            "甘肃省新华书店有限责任公司",
            schema,
            Map.of("studentName", studentName),
            Map.of(
                "policy_text", "根据相关政策，学校可代购教辅材料。\n第二行政策说明。",
                "bureau_supervision_phone", "0931-87654321",
                "directory_pdf", "https://example.com/catalog.pdf"),
            "兰州一中",
            "七年级",
            "2班",
            "0931-12345678",
            signaturePng(),
            LocalDateTime.of(2026, 12, 4, 10, 0));
    }

    private static byte[] signaturePng() throws IOException {
        BufferedImage image = new BufferedImage(40, 20, BufferedImage.TYPE_INT_ARGB);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        return out.toByteArray();
    }

    private static byte[] jpegBytes(int width, int height) throws IOException {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, "jpg", out);
        return out.toByteArray();
    }

    private static byte[] pngBytes(int width, int height) throws IOException {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        return out.toByteArray();
    }

    private static int pageCount(byte[] pdf) throws IOException {
        try (PDDocument doc = PDDocument.load(new ByteArrayInputStream(pdf))) {
            return doc.getNumberOfPages();
        }
    }

    private static String extract(byte[] pdf) throws IOException {
        try (PDDocument doc = PDDocument.load(new ByteArrayInputStream(pdf))) {
            return new PDFTextStripper().getText(doc);
        }
    }

    private static String lineContaining(String text, String needle) {
        for (String line : text.split("\n")) {
            if (line.contains(needle)) {
                return line;
            }
        }
        return null;
    }

    /** 读出包含指定文本的行首字符纵坐标（基线）。 */
    private static double footerY(byte[] pdf, String needle) throws IOException {
        YProbe probe = new YProbe(needle);
        try (PDDocument doc = PDDocument.load(new ByteArrayInputStream(pdf))) {
            probe.getText(doc);
        }
        assertThat(probe.y).as("未找到文本：" + needle).isNotNull();
        return probe.y;
    }

    private static final class YProbe extends PDFTextStripper {
        private final String needle;
        private Double y;

        YProbe(String needle) throws IOException {
            this.needle = needle;
        }

        @Override
        protected void writeString(String text, List<TextPosition> positions) throws IOException {
            if (y == null && !positions.isEmpty() && text.contains(needle)) {
                y = (double) positions.get(0).getYDirAdj();
            }
            super.writeString(text, positions);
        }
    }

    /** 记录首个包含指定文本的行其首字符横坐标，用于断言左/右对齐。 */
    private static final class FirstCharXOf extends PDFTextStripper {
        private final String needle;
        private Double x;

        FirstCharXOf(String needle) throws IOException {
            this.needle = needle;
        }

        @Override
        protected void writeString(String text, List<TextPosition> positions) throws IOException {
            if (x == null && !positions.isEmpty() && text.contains(needle)) {
                x = (double) positions.get(0).getXDirAdj();
            }
            super.writeString(text, positions);
        }
    }

    /** 记录「学生姓名」「签字日期」两行首字符的横坐标，用于断言对齐。 */
    private static final class PositionStripper extends PDFTextStripper {
        private Double nameX;
        private Double dateX;

        PositionStripper() throws IOException {
            super();
        }

        @Override
        protected void writeString(String text, List<TextPosition> positions) throws IOException {
            if (!positions.isEmpty()) {
                double x = positions.get(0).getXDirAdj();
                if (nameX == null && text.contains("学生姓名")) {
                    nameX = x;
                }
                if (dateX == null && text.contains("签字日期")) {
                    dateX = x;
                }
            }
            super.writeString(text, positions);
        }
    }
}
