package com.bookstore.qrcode.service;

import com.bookstore.qrcode.dto.DocSchema;
import com.bookstore.qrcode.dto.DocSchema.Block;
import com.bookstore.qrcode.dto.DocSchema.Section;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.openhtmltopdf.pdfboxout.PdfRendererBuilder;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.apache.pdfbox.pdmodel.graphics.image.JPEGFactory;
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;
import org.springframework.web.util.HtmlUtils;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Base64;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 把一份已签署的文书渲染为 A4 PDF 存档件。
 *
 * <p>输入是提交时的模板快照（{@link TemplateSnapshot}）、字段答案与地区变量快照，因此只要快照不变，
 * 旧文书可原样重生成。所有模板/用户文本在拼入 XHTML 前都经 {@link HtmlUtils#htmlEscape(String)}，
 * 签字图则以服务端生成的 base64 PNG data URI 嵌入。字体使用随包捆绑的 NotoSansSC，保证 Linux
 * 服务器中文正常显示。
 */
@Service
public class DocPdfService {

    private static final String FONT_RESOURCE = "fonts/NotoSansSC-Regular.ttf";
    private static final String FONT_FAMILY = "NotoSansSC";
    private static final DateTimeFormatter CN_DATE = DateTimeFormatter.ofPattern("yyyy年MM月dd日");
    private static final ObjectMapper SNAPSHOT_MAPPER = new ObjectMapper();

    /** CJK 部首补充/康熙部首码位：与统一汉字共用字形，需从字体 cmap 的反查中剥离。 */
    private static final int RADICAL_ALIAS_START = 0x2E80;
    private static final int RADICAL_ALIAS_END = 0x2FDF;

    private static volatile byte[] canonicalFont;

    private static final String CSS = """
        @page {
          size: A4;
          margin: 18mm;
          @bottom-center {
            content: "第 " counter(page) " 页";
            font-family: "NotoSansSC";
            font-size: 9pt;
            color: #555555;
          }
        }
        body {
          font-family: "NotoSansSC";
          font-size: 10.5pt;
          line-height: 1.7;
          color: #000000;
        }
        h1.title {
          text-align: center;
          font-size: 18pt;
          margin: 0 0 3mm 0;
        }
        div.subtitle {
          text-align: center;
          font-size: 11pt;
          margin: 0 0 8mm 0;
        }
        h2 {
          font-size: 12.5pt;
          margin: 6mm 0 2mm 0;
          padding-left: 3mm;
          border-left: 3px solid #333333;
        }
        p {
          margin: 0 0 2mm 0;
        }
        p.paragraph {
          white-space: pre-wrap;
        }
        p.date {
          text-align: right;
        }
        table.info {
          width: 100%;
          border-collapse: collapse;
          margin: 0 0 2mm 0;
        }
        table.info td {
          width: 50%;
          padding: 0 3mm 1mm 0;
          vertical-align: top;
        }
        span.label {
          font-weight: bold;
        }
        div.signature {
          text-align: right;
          margin: 3mm 0 2mm 0;
        }
        div.signature img {
          max-height: 30mm;
          max-width: 60mm;
        }
        div.footer {
          margin-top: 12mm;
          text-align: right;
        }
        """;

    /** 渲染一份文书所需全部数据；均由提交时的快照与字段答案组成。 */
    public record DocPdfContext(String title,
                                String subtitle,
                                String footerText,
                                DocSchema schema,
                                Map<String, Object> fieldData,
                                Map<String, Object> regionVars,
                                String schoolName,
                                String grade,
                                String className,
                                String schoolPhone,
                                byte[] signaturePng,
                                LocalDateTime submittedAt) {
    }

    /** 提交时存档的模板快照，用于日后按原样重生成 PDF。 */
    public record TemplateSnapshot(String title, String subtitle, String footerText, DocSchema schema) {
    }

    /** 生成 PDF 字节；失败抛 {@link IllegalStateException}（调用方按可重试错误处理）。 */
    public byte[] render(DocPdfContext ctx) {
        if (ctx == null) {
            throw new IllegalArgumentException("PDF 上下文不能为空");
        }
        String html = buildHtml(ctx);
        try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PdfRendererBuilder builder = new PdfRendererBuilder();
            builder.useFont(() -> new ByteArrayInputStream(canonicalFontBytes()), FONT_FAMILY);
            builder.withHtmlContent(html, null);
            builder.toStream(out);
            builder.run();
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException("PDF 生成失败", e);
        }
    }

    /**
     * 把逐页图片（PNG/JPEG 字节）作为新的页追加到 PDF 末尾，等比缩放居中。
     *
     * <p>页尺寸沿用原 PDF 首页；空输入或无可解码图片时原样返回 {@code basePdf}，
     * 保证「没有目录」时成稿不变。逐张解码、及时 {@code flush()}，控制峰值内存。</p>
     */
    public byte[] appendImages(byte[] basePdf, List<byte[]> images) {
        if (basePdf == null || basePdf.length == 0 || images == null || images.isEmpty()) {
            return basePdf;
        }
        try (PDDocument doc = PDDocument.load(basePdf)) {
            PDRectangle size = doc.getNumberOfPages() > 0
                ? doc.getPage(0).getMediaBox() : PDRectangle.A4;
            float pageWidth = size.getWidth();
            float pageHeight = size.getHeight();
            int basePageCount = doc.getNumberOfPages();
            int appendedCount = 0;
            PDType0Font footerFont = null;
            for (byte[] image : images) {
                if (image == null || image.length == 0) {
                    continue;
                }
                PDImageXObject xObject;
                BufferedImage buffered = null;
                if (isJpeg(image)) {
                    // JPEG 直接以 DCTDecode 透传，避免无损重编码导致成稿体积膨胀。
                    xObject = JPEGFactory.createFromStream(doc, new ByteArrayInputStream(image));
                } else {
                    buffered = ImageIO.read(new ByteArrayInputStream(image));
                    if (buffered == null) {
                        continue;
                    }
                    xObject = LosslessFactory.createFromImage(doc, buffered);
                }
                if (footerFont == null) {
                    footerFont = PDType0Font.load(doc, new ByteArrayInputStream(canonicalFontBytes()), true);
                }
                PDPage page = new PDPage(new PDRectangle(pageWidth, pageHeight));
                doc.addPage(page);
                try (PDPageContentStream content = new PDPageContentStream(doc, page)) {
                    float scale = Math.min(pageWidth / xObject.getWidth(), pageHeight / xObject.getHeight());
                    float drawWidth = xObject.getWidth() * scale;
                    float drawHeight = xObject.getHeight() * scale;
                    content.drawImage(xObject, (pageWidth - drawWidth) / 2f,
                        (pageHeight - drawHeight) / 2f, drawWidth, drawHeight);
                    drawFooter(content, footerFont, pageWidth, basePageCount + ++appendedCount);
                }
                if (buffered != null) {
                    buffered.flush();
                }
            }
            boolean appended = appendedCount > 0;
            if (!appended) {
                return basePdf;
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            doc.save(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException("追加目录图片页失败", e);
        }
    }

    /** 依据文件头 SOI 标记（FF D8 FF）识别 JPEG。 */
    private static boolean isJpeg(byte[] bytes) {
        return bytes.length >= 3
            && (bytes[0] & 0xff) == 0xFF && (bytes[1] & 0xff) == 0xD8 && (bytes[2] & 0xff) == 0xFF;
    }

    /** 在目录附页底部居中画「第 N 页」，字号与颜色沿用正文页脚。 */
    private static void drawFooter(PDPageContentStream content, PDType0Font font,
                                   float pageWidth, int pageNo) throws IOException {
        String text = "第 " + pageNo + " 页";
        float fontSize = 9f;
        float textWidth = font.getStringWidth(text) / 1000f * fontSize;
        content.setNonStrokingColor(85, 85, 85);
        content.beginText();
        content.setFont(font, fontSize);
        // 22pt 与 HTML @page 底部页脚基线一致（正文 18mm 页边距下实测），保证翻页时页码在同一高度。
        content.newLineAtOffset((pageWidth - textWidth) / 2f, 22f);
        content.showText(text);
        content.endText();
    }

    /** 把标题/副标题/页脚/schema 序列化为快照 JSON（提交与成稿页复用）。 */
    public static String snapshotJson(String title, String subtitle, String footerText, DocSchema schema) {
        try {
            return SNAPSHOT_MAPPER.writeValueAsString(
                new TemplateSnapshot(title, subtitle, footerText, schema));
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("模板快照序列化失败", e);
        }
    }

    /** 解析提交时存档的模板快照 JSON。 */
    public static TemplateSnapshot parseSnapshot(String json) {
        try {
            return SNAPSHOT_MAPPER.readValue(json, TemplateSnapshot.class);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("模板快照解析失败", e);
        }
    }

    /**
     * 读取捆绑字体并剥离部首别名（只做一次，之后复用字节）。
     *
     * <p>NotoSansSC 的 format-12 cmap 把同一字形同时映射到统一汉字与对应部首（如「生」与 U+2F63）。
     * PDFBox 反推 ToUnicode 时取码位较小者，会把「生」提取成「⽣」，导致 PDF 文本不可检索/复制。
     * 这里把完全落在部首区的 cmap 组起始字形置 0（.notdef），只保留统一汉字映射。
     */
    private static byte[] canonicalFontBytes() {
        byte[] cached = canonicalFont;
        if (cached == null) {
            synchronized (DocPdfService.class) {
                cached = canonicalFont;
                if (cached == null) {
                    cached = stripRadicalAliases(readFont(FONT_RESOURCE));
                    canonicalFont = cached;
                }
            }
        }
        return cached;
    }

    private static byte[] readFont(String resource) {
        try (InputStream in = new ClassPathResource(resource).getInputStream()) {
            return in.readAllBytes();
        } catch (IOException e) {
            throw new UncheckedIOException("无法读取字体 " + resource, e);
        }
    }

    private static byte[] stripRadicalAliases(byte[] font) {
        byte[] out = font.clone();
        int numTables = u16(out, 4);
        for (int i = 0; i < numTables; i++) {
            int record = 12 + i * 16;
            if (!"cmap".equals(new String(out, record, 4, StandardCharsets.US_ASCII))) {
                continue;
            }
            int tableOffset = (int) u32(out, record + 8);
            long tableLength = u32(out, record + 12);
            int subtableCount = u16(out, tableOffset + 2);
            for (int s = 0; s < subtableCount; s++) {
                int encodingRecord = tableOffset + 4 + s * 8;
                int subtableOffset = tableOffset + (int) u32(out, encodingRecord + 4);
                if (u16(out, subtableOffset) != 12) {
                    continue;
                }
                long groupCount = u32(out, subtableOffset + 12);
                int groupOffset = subtableOffset + 16;
                for (int g = 0; g < groupCount; g++, groupOffset += 12) {
                    long start = u32(out, groupOffset);
                    long end = u32(out, groupOffset + 4);
                    if (start >= RADICAL_ALIAS_START && end <= RADICAL_ALIAS_END) {
                        writeU32(out, groupOffset + 8, 0);
                    }
                }
            }
            writeU32(out, record + 4, tableChecksum(out, tableOffset, tableLength));
        }
        return out;
    }

    private static int u16(byte[] data, int offset) {
        return ((data[offset] & 0xff) << 8) | (data[offset + 1] & 0xff);
    }

    private static long u32(byte[] data, int offset) {
        return ((long) (data[offset] & 0xff) << 24)
            | ((data[offset + 1] & 0xff) << 16)
            | ((data[offset + 2] & 0xff) << 8)
            | (data[offset + 3] & 0xff);
    }

    private static void writeU32(byte[] data, int offset, long value) {
        data[offset] = (byte) (value >>> 24);
        data[offset + 1] = (byte) (value >>> 16);
        data[offset + 2] = (byte) (value >>> 8);
        data[offset + 3] = (byte) value;
    }

    private static long tableChecksum(byte[] data, int offset, long length) {
        long sum = 0;
        for (long i = 0; i < length; i += 4) {
            long word = 0;
            for (int j = 0; j < 4; j++) {
                word <<= 8;
                long position = i + j;
                if (position < length) {
                    word |= data[offset + (int) position] & 0xff;
                }
            }
            sum = (sum + word) & 0xffffffffL;
        }
        return sum;
    }

    private String buildHtml(DocPdfContext ctx) {
        Map<String, Object> fieldData = ctx.fieldData() == null ? Map.of() : ctx.fieldData();
        Map<String, Object> regionVars = ctx.regionVars() == null ? Map.of() : ctx.regionVars();

        StringBuilder body = new StringBuilder();
        body.append("<h1 class=\"title\">").append(esc(ctx.title())).append("</h1>");
        if (notBlank(ctx.subtitle())) {
            body.append("<div class=\"subtitle\">").append(esc(ctx.subtitle())).append("</div>");
        }

        if (ctx.schema() != null && ctx.schema().sections() != null) {
            for (int s = 0; s < ctx.schema().sections().size(); s++) {
                Section section = ctx.schema().sections().get(s);
                if (section == null) {
                    continue;
                }
                body.append("<h2>").append(esc(section.title())).append("</h2>");
                if (section.blocks() == null) {
                    continue;
                }
                List<Block> blocks = section.blocks();
                for (int b = 0; b < blocks.size(); b++) {
                    if (!isPairableField(blocks.get(b))) {
                        // 非字段或 fullWidth 字段：独占整行（后者经 appendBlock 走普通段落）。
                        appendBlock(body, ctx, fieldData, regionVars, blocks.get(b), s, b);
                        continue;
                    }
                    int end = b;
                    while (end < blocks.size() && isPairableField(blocks.get(end))) {
                        end++;
                    }
                    if (end - b >= 2) {
                        // 连续的普通字段两两并排，做成信息表；单字段仍独占一行。
                        appendFieldTable(body, ctx, fieldData, blocks.subList(b, end));
                    } else {
                        appendBlock(body, ctx, fieldData, regionVars, blocks.get(b), s, b);
                    }
                    b = end - 1;
                }
            }
        }

        if (notBlank(ctx.footerText())) {
            body.append("<div class=\"footer\">").append(esc(ctx.footerText())).append("</div>");
        }

        return "<!DOCTYPE html><html xmlns=\"http://www.w3.org/1999/xhtml\"><head>"
            + "<meta http-equiv=\"Content-Type\" content=\"text/html; charset=UTF-8\"/>"
            + "<style>" + CSS + "</style></head><body>" + body + "</body></html>";
    }

    private static boolean isField(Block block) {
        return block != null && "field".equals(block.type());
    }

    /** 可与相邻字段并排的字段：普通 field，且未标记 fullWidth（整行）。 */
    private static boolean isPairableField(Block block) {
        return isField(block) && !block.fullWidth();
    }

    /** 把一串连续字段两两并排渲染成两列表格；奇数个时末行右格留空。 */
    private void appendFieldTable(StringBuilder body, DocPdfContext ctx,
                                  Map<String, Object> fieldData, List<Block> fields) {
        body.append("<table class=\"info\">");
        for (int i = 0; i < fields.size(); i += 2) {
            body.append("<tr>");
            appendFieldCell(body, ctx, fieldData, fields.get(i));
            if (i + 1 < fields.size()) {
                appendFieldCell(body, ctx, fieldData, fields.get(i + 1));
            } else {
                body.append("<td></td>");
            }
            body.append("</tr>");
        }
        body.append("</table>");
    }

    private void appendFieldCell(StringBuilder body, DocPdfContext ctx,
                                 Map<String, Object> fieldData, Block block) {
        body.append("<td>")
            .append(labelSpan(block.label()))
            .append("<span class=\"value\">").append(esc(fieldValue(ctx, fieldData, block)))
            .append("</span></td>");
    }

    private void appendBlock(StringBuilder body,
                             DocPdfContext ctx,
                             Map<String, Object> fieldData,
                             Map<String, Object> regionVars,
                             Block block,
                             int sectionIndex,
                             int blockIndex) {
        if (block == null) {
            return;
        }
        String type = block.type() == null ? "" : block.type();
        switch (type) {
            case "paragraph" -> body.append("<p class=\"paragraph\">").append(esc(block.text())).append("</p>");
            case "regionText" -> body.append("<p class=\"paragraph\">")
                .append(esc(valueText(regionVars.get(block.key())))).append("</p>");
            case "field" -> body.append("<p>")
                .append(labelSpan(block.label()))
                .append("<span class=\"value\">").append(esc(fieldValue(ctx, fieldData, block))).append("</span></p>");
            case "readonly" -> body.append("<p>")
                .append(labelSpan(block.label()))
                .append("<span class=\"value\">").append(esc(readonlyValue(ctx, regionVars, block))).append("</span></p>");
            case "link" -> {
                // 目录以附页形式并入成稿（见 DocPdfGenerationService#loadCatalogImages），正文不再打印链接
            }
            case "consent" -> body.append("<p class=\"consent\">✓ ").append(esc(block.text())).append("</p>");
            case "signature" -> appendSignature(body, ctx, block);
            case "date" -> body.append("<p class=\"date\">")
                .append(labelSpan(block.label()))
                .append("<span class=\"value\">")
                .append(esc(dateValue(ctx, fieldData, block, sectionIndex, blockIndex)))
                .append("</span></p>");
            default -> {
                // 未知块类型：schema 校验已拒绝，此处静默跳过
            }
        }
    }

    private void appendSignature(StringBuilder body, DocPdfContext ctx, Block block) {
        byte[] png = ctx.signaturePng();
        if (png == null || png.length == 0) {
            // 与有签字图时一致右对齐，而非落到正文左栏。
            body.append("<div class=\"signature\">")
                .append(labelSpan(block.label()))
                .append("<span class=\"value\">—</span></div>");
            return;
        }
        String dataUri = "data:image/png;base64," + Base64.getEncoder().encodeToString(png);
        body.append("<div class=\"signature\">");
        if (notBlank(block.label())) {
            body.append("<div>").append(esc(block.label())).append("：</div>");
        }
        body.append("<img src=\"").append(dataUri).append("\" alt=\"signature\"/></div>");
    }

    private String fieldValue(DocPdfContext ctx, Map<String, Object> fieldData, Block block) {
        String name = block.name();
        if ("standard".equals(block.input())) {
            Object standard = switch (name == null ? "" : name) {
                case "school" -> ctx.schoolName();
                case "grade" -> ctx.grade();
                case "class" -> ctx.className();
                default -> null;
            };
            if (standard != null && !String.valueOf(standard).isBlank()) {
                return valueText(standard);
            }
        }
        Object raw = name == null ? null : fieldData.get(name);
        if ("date".equals(block.input())) {
            return formatDateInput(raw);
        }
        return valueText(raw);
    }

    private String readonlyValue(DocPdfContext ctx, Map<String, Object> regionVars, Block block) {
        String source = block.source();
        if ("school_supervision_phone".equals(source)) {
            return valueText(ctx.schoolPhone());
        }
        if ("bureau_supervision_phone".equals(source)) {
            return valueText(regionVars.get("bureau_supervision_phone"));
        }
        return "—";
    }

    private String dateValue(DocPdfContext ctx, Map<String, Object> fieldData, Block block,
                             int sectionIndex, int blockIndex) {
        String mode = block.mode() == null ? "auto" : block.mode();
        if ("input".equals(mode)) {
            Object raw = ctx.schema() == null ? null : fieldData.get(ctx.schema().dateKey(sectionIndex, blockIndex));
            return formatDateInput(raw);
        }
        LocalDateTime submittedAt = ctx.submittedAt();
        return submittedAt == null ? "—" : submittedAt.toLocalDate().format(CN_DATE);
    }

    private static String formatDateInput(Object raw) {
        if (raw == null) {
            return "—";
        }
        String text = String.valueOf(raw);
        if (text.isBlank()) {
            return "—";
        }
        try {
            return LocalDate.parse(text).format(CN_DATE);
        } catch (DateTimeParseException e) {
            return text;
        }
    }

    private static String valueText(Object value) {
        if (value == null) {
            return "—";
        }
        if (value instanceof Collection<?> collection) {
            String joined = collection.stream()
                .filter(Objects::nonNull)
                .map(String::valueOf)
                .filter(s -> !s.isBlank())
                .reduce((a, b) -> a + "、" + b)
                .orElse("");
            return joined.isEmpty() ? "—" : joined;
        }
        if (value instanceof Object[] array) {
            return valueText(java.util.Arrays.asList(array));
        }
        String text = String.valueOf(value);
        return text.isBlank() ? "—" : text;
    }

    private static String labelSpan(String label) {
        return notBlank(label) ? "<span class=\"label\">" + esc(label) + "：</span>" : "";
    }

    /**
     * 所有用户/模板文本统一 HTML 转义后再拼入 XHTML。
     *
     * <p>必须用十进制数字实体（如 {@code &#8212;}）而非命名实体（如 {@code &mdash;}）：
     * 送入 openhtmltopdf 的 XHTML 无 DOCTYPE，未声明的命名实体会导致解析失败，
     * 而「—」等占位符在监督电话/目录链接缺失时必然出现。</p>
     */
    private static String esc(String value) {
        return value == null ? "" : HtmlUtils.htmlEscapeDecimal(value);
    }

    private static boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }
}
