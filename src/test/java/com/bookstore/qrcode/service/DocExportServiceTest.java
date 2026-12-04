package com.bookstore.qrcode.service;

import com.bookstore.qrcode.dto.DocStatsFilter;
import com.bookstore.qrcode.entity.DocSubmission;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link DocExportService} 单元测试：Excel 双 sheet 结构与 ZIP 打包/跳过/重名/非法字符。
 *
 * @author Bookstore Dev
 * @since 2026-12-04
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("DocExportService Excel/ZIP 导出")
class DocExportServiceTest {

    private static final DocStatsFilter FILTER =
        new DocStatsFilter("兰州市", "城关区", null, null, null, null, null);

    @Mock
    private DocStatsService statsService;
    @Mock
    private DocDocumentStorageService storage;

    private DocExportService service;

    @BeforeEach
    void setUp() {
        service = new DocExportService(statsService, storage);
    }

    private static DocStatsService.DetailRow detail(long id, String school, String grade,
                                                    String className, String student,
                                                    String pdfKey, boolean voided) {
        DocSubmission submission = DocSubmission.builder()
            .id(id)
            .schoolName(school).grade(grade).className(className)
            .pdfKey(pdfKey)
            .pdfUrl(pdfKey == null ? null : "https://oss.example.com/" + pdfKey)
            .voided(voided)
            .submittedAt(LocalDateTime.of(2026, 12, 3, 10, 0))
            .build();
        return new DocStatsService.DetailRow(submission, student, "张父", "13800000000");
    }

    private static List<String> zipEntryNames(ByteArrayOutputStream out) throws Exception {
        List<String> names = new ArrayList<>();
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(out.toByteArray()))) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                names.add(entry.getName());
            }
        }
        return names;
    }

    @Test
    @DisplayName("Excel 含「汇总」「明细」两个 sheet 与正确表头")
    void excelHasSummaryAndDetailSheets() throws Exception {
        when(statsService.summary(any())).thenReturn(List.of(
            new DocStatsService.SummaryRow("兰州市", "城关区", "兰州一中", "七年级", "2班", 3, 2)));
        when(statsService.allDetails(any())).thenReturn(List.of(
            detail(1L, "兰州一中", "七年级", "2班", "张三", "doc-pdfs/a.pdf", false)));

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        service.writeExcel(FILTER, out);

        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(out.toByteArray()))) {
            assertThat(wb.getNumberOfSheets()).isEqualTo(2);
            assertThat(wb.getSheetAt(0).getSheetName()).isEqualTo("汇总");
            assertThat(wb.getSheetAt(1).getSheetName()).isEqualTo("明细");
            assertThat(wb.getSheetAt(1).getRow(0).getCell(1).getStringCellValue())
                .isEqualTo("学生姓名");
        }
    }

    @Test
    @DisplayName("汇总行数值写入 Excel")
    void excelWritesSummaryValues() throws Exception {
        when(statsService.summary(any())).thenReturn(List.of(
            new DocStatsService.SummaryRow("兰州市", "城关区", "兰州一中", "七年级", "2班", 3, 2)));
        when(statsService.allDetails(any())).thenReturn(List.of());

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        service.writeExcel(FILTER, out);

        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(out.toByteArray()))) {
            Sheet summary = wb.getSheetAt(0);
            Row row = summary.getRow(1);
            assertThat(row.getCell(2).getStringCellValue()).isEqualTo("兰州一中");
            assertThat(row.getCell(5).getNumericCellValue()).isEqualTo(3d);
            assertThat(row.getCell(6).getNumericCellValue()).isEqualTo(2d);
        }
    }

    @Test
    @DisplayName("ZIP 按可辨文件名打包有效 PDF")
    void zipPacksReadableFilename() throws Exception {
        when(statsService.allDetails(any())).thenReturn(List.of(
            detail(1L, "兰州一中", "七年级", "2班", "张三", "doc-pdfs/a.pdf", false)));
        when(storage.readByKey("doc-pdfs/a.pdf")).thenReturn("%PDF".getBytes());

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        service.writeZip(FILTER, out);

        assertThat(zipEntryNames(out))
            .containsExactly("兰州一中_七年级_2班_张三_20261203.pdf");
    }

    @Test
    @DisplayName("作废与缺 PDF 的提交不导出")
    void skipsVoidedAndMissingPdf() throws Exception {
        when(statsService.allDetails(any())).thenReturn(List.of(
            detail(1L, "兰州一中", "七年级", "2班", "张三", "doc-pdfs/a.pdf", true),
            detail(2L, "兰州一中", "七年级", "2班", "李四", null, false)));

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        service.writeZip(FILTER, out);

        assertThat(zipEntryNames(out)).isEmpty();
        verify(storage, never()).ensureAvailable();
    }

    @Test
    @DisplayName("存储不可用时异常冒泡且不写出任何字节")
    void storageUnavailablePropagatesAndWritesNothing() {
        when(statsService.allDetails(any())).thenReturn(List.of(
            detail(1L, "兰州一中", "七年级", "2班", "张三", "doc-pdfs/a.pdf", false)));
        doThrow(new DocStorageUnavailableException("down")).when(storage).ensureAvailable();

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        assertThatThrownBy(() -> service.writeZip(FILTER, out))
            .isInstanceOf(DocStorageUnavailableException.class);
        assertThat(out.size()).isZero();
    }

    @Test
    @DisplayName("readByKey 返回 null 的行跳过，其余照常打包")
    void skipsNullBytesButKeepsOthers() throws Exception {
        when(statsService.allDetails(any())).thenReturn(List.of(
            detail(1L, "兰州一中", "七年级", "2班", "张三", "doc-pdfs/a.pdf", false),
            detail(2L, "兰州一中", "七年级", "2班", "李四", "doc-pdfs/b.pdf", false)));
        when(storage.readByKey("doc-pdfs/a.pdf")).thenReturn(null);
        when(storage.readByKey("doc-pdfs/b.pdf")).thenReturn("%PDF".getBytes());

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        service.writeZip(FILTER, out);

        assertThat(zipEntryNames(out))
            .containsExactly("兰州一中_七年级_2班_李四_20261203.pdf");
    }

    @Test
    @DisplayName("重名条目追加 _id")
    void duplicateNamesAppendId() throws Exception {
        when(statsService.allDetails(any())).thenReturn(List.of(
            detail(7L, "兰州一中", "七年级", "2班", "张三", "doc-pdfs/a.pdf", false),
            detail(8L, "兰州一中", "七年级", "2班", "张三", "doc-pdfs/b.pdf", false)));
        when(storage.readByKey("doc-pdfs/a.pdf")).thenReturn("%PDF".getBytes());
        when(storage.readByKey("doc-pdfs/b.pdf")).thenReturn("%PDF".getBytes());

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        service.writeZip(FILTER, out);

        assertThat(zipEntryNames(out)).containsExactly(
            "兰州一中_七年级_2班_张三_20261203.pdf",
            "兰州一中_七年级_2班_张三_20261203_8.pdf");
    }

    @Test
    @DisplayName("非法文件名字符替换为下划线")
    void sanitizesIllegalChars() throws Exception {
        when(statsService.allDetails(any())).thenReturn(List.of(
            detail(1L, "兰州/一中", "七年级", "2:班", "张*三", "doc-pdfs/a.pdf", false)));
        when(storage.readByKey("doc-pdfs/a.pdf")).thenReturn("%PDF".getBytes());

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        service.writeZip(FILTER, out);

        assertThat(zipEntryNames(out))
            .containsExactly("兰州_一中_七年级_2_班_张_三_20261203.pdf");
    }

    @Test
    @DisplayName("非法文件名字符全集 \\ / : * ? \" < > | 均替换为下划线")
    void sanitizesFullIllegalCharset() throws Exception {
        when(statsService.allDetails(any())).thenReturn(List.of(
            detail(1L, "兰\\州/一:中*?\"<>|", "七年级", "2班", "张三", "doc-pdfs/a.pdf", false)));
        when(storage.readByKey("doc-pdfs/a.pdf")).thenReturn("%PDF".getBytes());

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        service.writeZip(FILTER, out);

        assertThat(zipEntryNames(out))
            .containsExactly("兰_州_一_中_______七年级_2班_张三_20261203.pdf");
    }

    @Test
    @DisplayName("readByKey 返回 null 时跳过")
    void skipsWhenReadReturnsNull() throws Exception {
        when(statsService.allDetails(any())).thenReturn(List.of(
            detail(1L, "兰州一中", "七年级", "2班", "张三", "doc-pdfs/a.pdf", false)));
        when(storage.readByKey("doc-pdfs/a.pdf")).thenReturn(null);

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        service.writeZip(FILTER, out);

        assertThat(zipEntryNames(out)).isEmpty();
    }
}
