package com.bookstore.qrcode.service;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.encryption.AccessPermission;
import org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("教辅目录 PDF 转 PNG")
class DocCatalogImageConverterTest {

    private final DocCatalogImageConverter converter = new DocCatalogImageConverter();

    private static byte[] pdf(int pages) throws IOException {
        try (PDDocument doc = new PDDocument()) {
            for (int i = 0; i < pages; i++) {
                PDPage page = new PDPage(PDRectangle.A4);
                doc.addPage(page);
                try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                    cs.beginText();
                    cs.setFont(PDType1Font.HELVETICA, 18);
                    cs.newLineAtOffset(72, 720);
                    cs.showText("Page " + (i + 1));
                    cs.endText();
                }
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            doc.save(out);
            return out.toByteArray();
        }
    }

    @Test
    @DisplayName("单页与两页：按页输出 PNG")
    void convertsPages() throws Exception {
        List<byte[]> one = converter.convert(pdf(1));
        assertThat(one).hasSize(1);
        assertThat(one.get(0)).startsWith((byte) 0x89, (byte) 0x50, (byte) 0x4E, (byte) 0x47);

        assertThat(converter.convert(pdf(2))).hasSize(2);
    }

    @Test
    @DisplayName("超过 30 页被拒绝")
    void rejectsTooManyPages() throws Exception {
        assertThatThrownBy(() -> converter.convert(pdf(31)))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("30");
    }

    @Test
    @DisplayName("非法字节中文报错")
    void rejectsInvalidBytes() {
        assertThatThrownBy(() -> converter.convert(new byte[]{1, 2, 3}))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("无法解析");
    }

    @Test
    @DisplayName("加密 PDF 中文报错")
    void rejectsEncrypted() throws Exception {
        byte[] encrypted;
        try (PDDocument doc = new PDDocument()) {
            doc.addPage(new PDPage(PDRectangle.A4));
            AccessPermission ap = new AccessPermission();
            doc.protect(new StandardProtectionPolicy("owner", "user", ap));
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            doc.save(out);
            encrypted = out.toByteArray();
        }
        assertThatThrownBy(() -> converter.convert(encrypted))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("无法解析");
    }
}
