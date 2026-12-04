package com.bookstore.qrcode.controller;

import com.bookstore.qrcode.dto.DocStatsFilter;
import com.bookstore.qrcode.repository.DocSubmissionRepository;
import com.bookstore.qrcode.repository.QrCodeRepository;
import com.bookstore.qrcode.service.DocExportService;
import com.bookstore.qrcode.service.DocStatsService;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpHeaders;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 文书统计后台：分组汇总、明细分页、疑似重复排查与作废/恢复。
 *
 * <p>筛选维度：市州 → 区县（联动）、学校、年级、班级、日期区间；「本学期」按钮以
 * {@code preset=semester} 覆盖显式日期。疑似重复视图（{@code view=suspicious}）按
 * 「同校同年级同班同姓名」「同客户同活码」两组规则列出多份提交。</p>
 *
 * <p>「已作废」视图（{@code view=voided}）沿用相同筛选条件列出已作废提交并提供恢复入口。
 * 导出链接（{@code /export.xlsx}、{@code /export.zip}）携带当前筛选参数（不含 view）。</p>
 *
 * @author Bookstore Dev
 * @since 2026-12-04
 */
@Slf4j
@Controller
@RequestMapping("/admin/doc-stats")
@RequiredArgsConstructor
public class AdminDocStatsController {

    private static final int PAGE_SIZE = 30;
    private static final int DEFAULT_SUSPICIOUS_DAYS = 90;
    private static final DateTimeFormatter EXPORT_FILE_DATE =
        DateTimeFormatter.ofPattern("yyyyMMdd");
    private static final String XLSX_CONTENT_TYPE =
        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
    private static final String ZIP_CONTENT_TYPE = "application/zip";

    private final DocStatsService statsService;
    private final DocExportService exportService;
    private final DocSubmissionRepository submissionRepo;
    private final QrCodeRepository qrCodeRepo;

    @GetMapping
    public String list(@RequestParam(required = false) String city,
                       @RequestParam(required = false) String district,
                       @RequestParam(required = false) String school,
                       @RequestParam(required = false) String grade,
                       @RequestParam(required = false) String className,
                       @RequestParam(required = false)
                           @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                       @RequestParam(required = false)
                           @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                       @RequestParam(required = false) String preset,
                       @RequestParam(required = false) String view,
                       @RequestParam(required = false) Integer days,
                       @RequestParam(defaultValue = "false") boolean all,
                       @RequestParam(defaultValue = "0") int page,
                       Model model) {
        city = blankToNull(city);
        district = blankToNull(district);
        school = blankToNull(school);
        grade = blankToNull(grade);
        className = blankToNull(className);
        view = blankToNull(view);

        boolean semesterPreset = preset != null && "semester".equalsIgnoreCase(preset.trim());
        DocStatsFilter filter = statsService.resolveFilter(
            new DocStatsFilter(city, district, school, grade, className, from, to),
            semesterPreset, LocalDate.now());

        boolean suspiciousView = "suspicious".equals(view);
        boolean voidedView = "voided".equals(view);
        if (suspiciousView) {
            Integer suspiciousDays = all ? null
                : (days == null || days <= 0 ? DEFAULT_SUSPICIOUS_DAYS : days);
            model.addAttribute("suspicious", statsService.suspicious(suspiciousDays));
            model.addAttribute("days", days == null ? DEFAULT_SUSPICIOUS_DAYS : days);
            model.addAttribute("all", all);
            model.addAttribute("isSuspicious", true);
            model.addAttribute("isVoided", false);
        } else if (voidedView) {
            model.addAttribute("voidedPage", statsService.voidedDetails(filter,
                PageRequest.of(Math.max(0, page), PAGE_SIZE)));
            model.addAttribute("isSuspicious", false);
            model.addAttribute("isVoided", true);
        } else {
            model.addAttribute("summaries", statsService.summary(filter));
            model.addAttribute("detailsPage",
                statsService.details(filter, PageRequest.of(Math.max(0, page), PAGE_SIZE)));
            model.addAttribute("isSuspicious", false);
            model.addAttribute("isVoided", false);
        }

        model.addAttribute("view", view);
        model.addAttribute("city", filter.city());
        model.addAttribute("district", filter.district());
        model.addAttribute("school", filter.school());
        model.addAttribute("grade", filter.grade());
        model.addAttribute("className", filter.className());
        model.addAttribute("from", filter.from());
        model.addAttribute("to", filter.to());
        model.addAttribute("semesterPreset", semesterPreset);
        model.addAttribute("page", Math.max(0, page));

        // 分页/导出链接保留当前筛选条件（不含 page）；导出不携带 view/days/all。
        String filterQuery = buildFilterQuery(filter.city(), filter.district(), filter.school(),
            filter.grade(), filter.className(), filter.from(), filter.to());
        String pageQuery = filterQuery;
        if (view != null && !view.isBlank()) {
            pageQuery = pageQuery.isEmpty() ? "view=" + urlEncode(view)
                : pageQuery + "&view=" + urlEncode(view);
        }
        model.addAttribute("pageBase", "/admin/doc-stats?"
            + (pageQuery.isEmpty() ? "" : pageQuery + "&"));
        model.addAttribute("exportQuery", filterQuery.isEmpty() ? "" : "?" + filterQuery);

        populateFilterOptions(model);
        return "admin/doc-stats";
    }

    /**
     * 导出当前筛选条件下的 Excel：sheet「汇总」为分组统计，sheet「明细」为有效提交明细。
     *
     * <p>只接受 city/district/school/grade/className/from/to/preset 参数；导出不区分
     * view/days/all，故不接受这些参数。{@code preset=semester} 时以当前学期覆盖日期区间。</p>
     */
    @GetMapping("/export.xlsx")
    public void exportExcel(@RequestParam(required = false) String city,
                            @RequestParam(required = false) String district,
                            @RequestParam(required = false) String school,
                            @RequestParam(required = false) String grade,
                            @RequestParam(required = false) String className,
                            @RequestParam(required = false)
                                @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                            @RequestParam(required = false)
                                @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                            @RequestParam(required = false) String preset,
                            HttpServletResponse response) throws IOException {
        DocStatsFilter filter = resolveExportFilter(city, district, school, grade, className,
            from, to, preset);
        prepareDownload(response, XLSX_CONTENT_TYPE,
            "doc-stats-" + LocalDate.now().format(EXPORT_FILE_DATE) + ".xlsx");
        exportService.writeExcel(filter, response.getOutputStream());
    }

    /**
     * 导出当前筛选条件下的有效成稿 PDF 压缩包，单个文件名为
     * {@code {学校}_{年级}_{班级}_{学生姓名}_{yyyyMMdd}.pdf}。
     *
     * <p>参数范围与 {@link #exportExcel} 一致；单份 PDF 缺失或读取失败只跳过该份并记录 WARN。</p>
     */
    @GetMapping("/export.zip")
    public void exportZip(@RequestParam(required = false) String city,
                          @RequestParam(required = false) String district,
                          @RequestParam(required = false) String school,
                          @RequestParam(required = false) String grade,
                          @RequestParam(required = false) String className,
                          @RequestParam(required = false)
                              @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                          @RequestParam(required = false)
                              @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                          @RequestParam(required = false) String preset,
                          HttpServletResponse response) throws IOException {
        DocStatsFilter filter = resolveExportFilter(city, district, school, grade, className,
            from, to, preset);
        prepareDownload(response, ZIP_CONTENT_TYPE,
            "doc-submissions-" + LocalDate.now().format(EXPORT_FILE_DATE) + ".zip");
        exportService.writeZip(filter, response.getOutputStream());
    }

    @PostMapping("/{id}/void")
    public String voidSubmission(@PathVariable Long id,
                                 @RequestParam(required = false) String reason,
                                 @RequestParam(required = false) String city,
                                 @RequestParam(required = false) String district,
                                 @RequestParam(required = false) String school,
                                 @RequestParam(required = false) String grade,
                                 @RequestParam(required = false) String className,
                                 @RequestParam(required = false)
                                     @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                 @RequestParam(required = false)
                                     @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                                 @RequestParam(required = false) String view,
                                 @RequestParam(defaultValue = "0") int page,
                                 Authentication authentication,
                                 RedirectAttributes redirect) {
        try {
            statsService.voidSubmission(id, reason, operator(authentication));
            redirect.addFlashAttribute("message", "已作废提交 #" + id);
        } catch (Exception e) {
            log.warn("作废文书提交失败: id={}", id, e);
            redirect.addFlashAttribute("error", messageOf(e));
        }
        return redirectBack(city, district, school, grade, className, from, to, view, page);
    }

    @PostMapping("/{id}/restore")
    public String restoreSubmission(@PathVariable Long id,
                                    @RequestParam(required = false) String city,
                                    @RequestParam(required = false) String district,
                                    @RequestParam(required = false) String school,
                                    @RequestParam(required = false) String grade,
                                    @RequestParam(required = false) String className,
                                    @RequestParam(required = false)
                                        @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                    @RequestParam(required = false)
                                        @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                                    @RequestParam(required = false) String view,
                                    @RequestParam(defaultValue = "0") int page,
                                    Authentication authentication,
                                    RedirectAttributes redirect) {
        try {
            statsService.restoreSubmission(id, operator(authentication));
            redirect.addFlashAttribute("message", "已恢复提交 #" + id);
        } catch (Exception e) {
            log.warn("恢复文书提交失败: id={}", id, e);
            redirect.addFlashAttribute("error", messageOf(e));
        }
        return redirectBack(city, district, school, grade, className, from, to, view, page);
    }

    // ==================== 内部工具 ====================

    /** 导出用筛选解析：与列表页同一套规范化（含学期预设覆盖）。 */
    private DocStatsFilter resolveExportFilter(String city, String district, String school,
                                               String grade, String className, LocalDate from,
                                               LocalDate to, String preset) {
        boolean semesterPreset = preset != null && "semester".equalsIgnoreCase(preset.trim());
        return statsService.resolveFilter(
            new DocStatsFilter(blankToNull(city), blankToNull(district), blankToNull(school),
                blankToNull(grade), blankToNull(className), from, to),
            semesterPreset, LocalDate.now());
    }

    /** 设置附件下载响应头；输出流由 Spring MVC 托管，服务层只写不关闭。 */
    private static void prepareDownload(HttpServletResponse response, String contentType,
                                        String filename) {
        response.setStatus(HttpServletResponse.SC_OK);
        response.setContentType(contentType);
        response.setHeader(HttpHeaders.CONTENT_DISPOSITION,
            "attachment; filename=\"" + filename + "\"");
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
    }

    private void populateFilterOptions(Model model) {
        // 城市 → 真实门店区县联动数据源（与地区文书配置同源）
        Map<String, List<String>> cityDistricts = new LinkedHashMap<>();
        List<Object[]> pairs = qrCodeRepo.findDistinctCityDistrictPairs();
        if (pairs != null) {
            for (Object[] pair : pairs) {
                if (pair == null || pair.length < 2 || pair[0] == null || pair[1] == null) {
                    continue;
                }
                cityDistricts.computeIfAbsent((String) pair[0], k -> new ArrayList<>())
                    .add((String) pair[1]);
            }
        }
        model.addAttribute("cities", cityDistricts.keySet());
        model.addAttribute("cityDistricts", cityDistricts);
        model.addAttribute("schoolOptions", submissionRepo.findDistinctSchools());
        model.addAttribute("gradeOptions", submissionRepo.findDistinctGrades());
        model.addAttribute("classOptions", submissionRepo.findDistinctClasses());
    }

    private String redirectBack(String city, String district, String school, String grade,
                                String className, LocalDate from, LocalDate to,
                                String view, int page) {
        StringBuilder sb = new StringBuilder("redirect:/admin/doc-stats?page=")
            .append(Math.max(0, page));
        appendParam(sb, "city", city);
        appendParam(sb, "district", district);
        appendParam(sb, "school", school);
        appendParam(sb, "grade", grade);
        appendParam(sb, "className", className);
        if (from != null) {
            appendParam(sb, "from", from.toString());
        }
        if (to != null) {
            appendParam(sb, "to", to.toString());
        }
        appendParam(sb, "view", view);
        return sb.toString();
    }

    private static void appendParam(StringBuilder sb, String name, String value) {
        if (value == null || value.isBlank()) {
            return;
        }
        if (sb.length() > 0 && sb.charAt(sb.length() - 1) != '?' && sb.charAt(sb.length() - 1) != '&') {
            sb.append('&');
        }
        sb.append(name).append('=')
            .append(URLEncoder.encode(value, StandardCharsets.UTF_8));
    }

    /** 拼接当前筛选条件的查询串（不含 page 与 view），各段以 {@code &} 分隔。 */
    private static String buildFilterQuery(String city, String district, String school, String grade,
                                           String className, LocalDate from, LocalDate to) {
        StringBuilder sb = new StringBuilder();
        appendQueryPart(sb, "city", city);
        appendQueryPart(sb, "district", district);
        appendQueryPart(sb, "school", school);
        appendQueryPart(sb, "grade", grade);
        appendQueryPart(sb, "className", className);
        if (from != null) {
            appendQueryPart(sb, "from", from.toString());
        }
        if (to != null) {
            appendQueryPart(sb, "to", to.toString());
        }
        return sb.toString();
    }

    private static void appendQueryPart(StringBuilder sb, String name, String value) {
        if (value == null || value.isBlank()) {
            return;
        }
        if (sb.length() > 0) {
            sb.append('&');
        }
        sb.append(name).append('=').append(urlEncode(value));
    }

    private static String urlEncode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static String operator(Authentication authentication) {
        return authentication != null && authentication.getName() != null
            ? authentication.getName() : "system";
    }

    private static String messageOf(Exception e) {
        return e.getMessage() != null ? e.getMessage() : "操作失败，请稍后重试";
    }
}
