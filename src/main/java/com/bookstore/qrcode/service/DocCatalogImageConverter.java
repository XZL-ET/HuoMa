package com.bookstore.qrcode.service;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.springframework.stereotype.Component;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

@Component
public class DocCatalogImageConverter {

    public static final int MAX_PAGES = 30;
    private static final int DPI = 150;
    private static final int MAX_EDGE = 2480;
    private static final String PARSE_ERROR = "目录 PDF 无法解析，请确认文件未加密或损坏";

    public List<byte[]> convert(byte[] pdf) {
        if (pdf == null || pdf.length == 0) {
            throw new IllegalArgumentException(PARSE_ERROR);
        }
        try (PDDocument doc = PDDocument.load(new ByteArrayInputStream(pdf))) {
            if (doc.isEncrypted()) {
                throw new IllegalArgumentException(PARSE_ERROR);
            }
            int pages = doc.getNumberOfPages();
            if (pages == 0) {
                throw new IllegalArgumentException(PARSE_ERROR);
            }
            if (pages > MAX_PAGES) {
                throw new IllegalArgumentException("目录页数过多（最多 30 页），请拆分后上传");
            }
            PDFRenderer renderer = new PDFRenderer(doc);
            List<byte[]> result = new ArrayList<>(pages);
            for (int i = 0; i < pages; i++) {
                BufferedImage image = renderer.renderImageWithDPI(i, DPI);
                int edge = Math.max(image.getWidth(), image.getHeight());
                if (edge > MAX_EDGE) {
                    image.flush();
                    image = renderer.renderImageWithDPI(i, (float) (DPI * (double) MAX_EDGE / edge));
                }
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                ImageIO.write(image, "png", out);
                image.flush();
                result.add(out.toByteArray());
            }
            return result;
        } catch (IOException e) {
            throw new IllegalArgumentException(PARSE_ERROR, e);
        }
    }
}
