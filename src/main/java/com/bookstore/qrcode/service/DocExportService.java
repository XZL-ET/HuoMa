package com.bookstore.qrcode.service;

import com.bookstore.qrcode.dto.DocStatsFilter;
import com.bookstore.qrcode.entity.DocSubmission;
import com.bookstore.qrcode.service.DocStatsService.DetailRow;
import com.bookstore.qrcode.service.DocStatsService.SummaryRow;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.streaming.SXSSFWorkbook;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * 文书统计 Excel 导出与成稿 PDF 批量 ZIP 导出。
 *
 * <p>Excel 使用 {@link SXSSFWorkbook} 流式写出，含「汇总」「明细」两个 sheet；明细只含
 * 有效提交，作废行即便出现也只标记状态、不作为导出主数据。ZIP 仅打包有效且 {@code pdfKey}
 * 非空的提交，写出前先预检存储可用性；单份读取返回空字节时跳过该份并在最后汇总一条 WARN，
 * 不使整包失败。</p>
 *
 * <p>两个方法都只向调用方 {@link OutputStream} 写出，不关闭该流，交由 Spring MVC 管理生命周期。</p>
 *
 * @author Bookstore Dev
 * @since 2026-12-04
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DocExportService {

    private static final int ROW_ACCESS_WINDOW = 200;
    private static final String STATUS_VALID = "有效";
    private static final String STATUS_VOIDED = "已作废";

    private static final String[] SUMMARY_HEADERS =
        {"市州", "区县", "学校", "年级", "班级", "有效份数", "去重家长数"};
    private static final int[] SUMMARY_WIDTHS = {14, 14, 24, 12, 12, 12, 14};

    private static final String[] DETAIL_HEADERS =
        {"提交时间", "学生姓名", "家长姓名", "联系电话", "学校", "年级", "班级", "状态", "成稿链接"};
    private static final int[] DETAIL_WIDTHS = {20, 12, 12, 16, 24, 12, 12, 10, 40};

    private static final DateTimeFormatter EXCEL_TIME =
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final DateTimeFormatter FILE_DATE = DateTimeFormatter.ofPattern("yyyyMMdd");

    /** 文件名非法字符（与 macOS/Windows 通用）：\ / : * ? " < > | */
    private static final String ILLEGAL_FILENAME_CHARS = "[\\\\/:*?\"<>|]";

    private final DocStatsService statsService;
    private final DocDocumentStorageService storage;

    /**
     * 写出 Excel：「汇总」sheet 为分组统计，「明细」sheet 为有效提交明细。
     *
     * @param filter 筛选条件（已由调用方解析学期预设）
     * @param out    响应输出流；本方法不关闭它
     */
    public void writeExcel(DocStatsFilter filter, OutputStream out) {
        SXSSFWorkbook workbook = new SXSSFWorkbook(ROW_ACCESS_WINDOW);
        try {
            CellStyle headerStyle = headerStyle(workbook);
            writeSummarySheet(workbook, headerStyle, statsService.summary(filter));
            writeDetailSheet(workbook, headerStyle, statsService.allDetails(filter));
            workbook.write(out);
            out.flush();
        } catch (IOException e) {
            throw new UncheckedIOException("导出 Excel 失败", e);
        } finally {
            workbook.dispose();
        }
    }

    /**
     * 写出 ZIP：每份有效提交一个 PDF 条目，文件名为
     * {@code {学校}_{年级}_{班级}_{学生姓名}_{yyyyMMdd}.pdf}。
     *
     * <p>若存在可导出提交，先 {@link DocDocumentStorageService#ensureAvailable()} 预检存储；
     * 存储不可用时异常向上冒泡，不产出空/部分 ZIP。单份读取返回空字节的跳过，循环结束后汇总
     * 一条 WARN。</p>
     *
     * @param filter 筛选条件（已由调用方解析学期预设）
     * @param out    响应输出流；本方法不关闭它
     */
    public void writeZip(DocStatsFilter filter, OutputStream out) {
        List<DetailRow> rows = exportableRows(statsService.allDetails(filter));
        if (!rows.isEmpty()) {
            storage.ensureAvailable();
        }
        Set<String> usedNames = new HashSet<>();
        int skipped = 0;
        try {
            ZipOutputStream zip = new ZipOutputStream(out, StandardCharsets.UTF_8);
            for (DetailRow row : rows) {
                DocSubmission submission = row.submission();
                String pdfKey = submission.getPdfKey();
                byte[] bytes = storage.readByKey(pdfKey);
                if (bytes == null) {
                    skipped++;
                    log.debug("导出 ZIP 跳过提交 {}：PDF 字节缺失 key={}",
                        submission.getId(), pdfKey);
                    continue;
                }
                String entryName = uniqueEntryName(submission, row.studentName(), usedNames);
                zip.putNextEntry(new ZipEntry(entryName));
                zip.write(bytes);
                zip.closeEntry();
            }
            zip.finish();
            zip.flush();
        } catch (IOException e) {
            throw new UncheckedIOException("导出 ZIP 失败", e);
        }
        if (skipped > 0) {
            log.warn("导出 ZIP 有 {} / {} 份 PDF 字节缺失已跳过", skipped, rows.size());
        }
    }

    // ==================== ZIP 内部工具 ====================

    /** 筛选可导出提交：非空、未作废、{@code pdfKey} 非空。 */
    private static List<DetailRow> exportableRows(List<DetailRow> rows) {
        List<DetailRow> result = new ArrayList<>();
        if (rows == null) {
            return result;
        }
        for (DetailRow row : rows) {
            if (row == null || row.submission() == null) {
                continue;
            }
            DocSubmission submission = row.submission();
            if (Boolean.TRUE.equals(submission.getVoided())) {
                continue;
            }
            String pdfKey = submission.getPdfKey();
            if (pdfKey == null || pdfKey.isBlank()) {
                continue;
            }
            result.add(row);
        }
        return result;
    }

    /** 生成条目文件名；重名时在 {@code .pdf} 前追加 {@code _{id}}。 */
    private static String uniqueEntryName(DocSubmission submission, String studentName,
                                          Set<String> usedNames) {
        String base = sanitize(safe(submission.getSchoolName())) + "_"
            + sanitize(safe(submission.getGrade())) + "_"
            + sanitize(safe(submission.getClassName())) + "_"
            + sanitize(safe(studentName)) + "_"
            + fileDate(submission);
        String name = base + ".pdf";
        if (!usedNames.add(name)) {
            name = base + "_" + submission.getId() + ".pdf";
            usedNames.add(name);
        }
        return name;
    }

    private static String fileDate(DocSubmission submission) {
        return submission.getSubmittedAt() == null ? ""
            : submission.getSubmittedAt().toLocalDate().format(FILE_DATE);
    }

    private static String safe(String value) {
        return value == null ? "" : value.trim();
    }

    private static String sanitize(String value) {
        return value.replaceAll(ILLEGAL_FILENAME_CHARS, "_");
    }

    // ==================== Excel 内部工具 ====================

    private static CellStyle headerStyle(Workbook workbook) {
        Font font = workbook.createFont();
        font.setBold(true);
        CellStyle style = workbook.createCellStyle();
        style.setFont(font);
        return style;
    }

    private static void writeHeader(Sheet sheet, CellStyle headerStyle, String[] headers) {
        Row row = sheet.createRow(0);
        for (int i = 0; i < headers.length; i++) {
            Cell cell = row.createCell(i);
            cell.setCellValue(headers[i]);
            cell.setCellStyle(headerStyle);
        }
    }

    private static void applyWidths(Sheet sheet, int[] widths) {
        for (int i = 0; i < widths.length; i++) {
            sheet.setColumnWidth(i, widths[i] * 256);
        }
    }

    private static void writeSummarySheet(Workbook workbook, CellStyle headerStyle,
                                          List<SummaryRow> rows) {
        Sheet sheet = workbook.createSheet("汇总");
        writeHeader(sheet, headerStyle, SUMMARY_HEADERS);
        int rowIndex = 1;
        for (SummaryRow row : rows) {
            Row excelRow = sheet.createRow(rowIndex++);
            excelRow.createCell(0).setCellValue(text(row.city()));
            excelRow.createCell(1).setCellValue(text(row.district()));
            excelRow.createCell(2).setCellValue(text(row.school()));
            excelRow.createCell(3).setCellValue(text(row.grade()));
            excelRow.createCell(4).setCellValue(text(row.className()));
            excelRow.createCell(5).setCellValue(row.count());
            excelRow.createCell(6).setCellValue(row.distinctCustomers());
        }
        applyWidths(sheet, SUMMARY_WIDTHS);
    }

    private static void writeDetailSheet(Workbook workbook, CellStyle headerStyle,
                                         List<DetailRow> rows) {
        Sheet sheet = workbook.createSheet("明细");
        writeHeader(sheet, headerStyle, DETAIL_HEADERS);
        int rowIndex = 1;
        for (DetailRow row : rows) {
            DocSubmission submission = row.submission();
            Row excelRow = sheet.createRow(rowIndex++);
            excelRow.createCell(0).setCellValue(submission.getSubmittedAt() == null
                ? "" : submission.getSubmittedAt().format(EXCEL_TIME));
            excelRow.createCell(1).setCellValue(text(row.studentName()));
            excelRow.createCell(2).setCellValue(text(row.parentName()));
            excelRow.createCell(3).setCellValue(text(row.phone()));
            excelRow.createCell(4).setCellValue(text(submission.getSchoolName()));
            excelRow.createCell(5).setCellValue(text(submission.getGrade()));
            excelRow.createCell(6).setCellValue(text(submission.getClassName()));
            excelRow.createCell(7).setCellValue(
                Boolean.TRUE.equals(submission.getVoided()) ? STATUS_VOIDED : STATUS_VALID);
            excelRow.createCell(8).setCellValue(text(submission.getPdfUrl()));
        }
        applyWidths(sheet, DETAIL_WIDTHS);
    }

    private static String text(String value) {
        return value == null ? "" : value;
    }
}
