# 学校管理导出 Excel 实现计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 在「学校管理」页提供导出 Excel，按当前筛选条件（keyword/city/district/categoryId）导出全部未删除学校，只查 school + school_category，流式写盘。

**Architecture:** 在 `AdminSchoolController` 新增 `GET /admin/schools/export`，复用列表页同一个 `SchoolRepository.search(...)` JPQL（`Pageable.unpaged()`），用 `SXSSFWorkbook(200)` 写 7 列；前端在筛选栏加一个带当前筛选值的下载链接。

**Tech Stack:** Spring Boot MVC + Spring Data JPA + Apache POI 5.4.0（SXSSF）+ Thymeleaf；测试用 JUnit 5 + Mockito + MockMvc + XSSFWorkbook 回读。

**Spec:** `docs/superpowers/specs/2026-11-29-school-export-design.md`

## Global Constraints

- 只查 `school` 与 `school_category`，**不得查询 `qr_access_log`**。
- 导出范围 = 未删除学校，筛选口径与列表页一致（复用 `search(...)`，不新增重复 JPQL）。
- 参数空串/空白归一化为 `null`（`trim()` 后 `isBlank()` 判空），与 `list` 一致。
- 必须用 `SXSSFWorkbook(200)` 流式写，`finally` 中 `dispose()` + `close()` 清理临时文件。
- 列固定为：序号、学校ID、学校名称、市州、区县、分类、有活码。
- 权限沿用 `/admin/schools/**` → `hasRole("ADMIN")`，不改 SecurityConfig。
- 不做异步任务、缓存、定时任务、导出预览、分页截断。

## Review Focus

- 前端下载链接会带空字符串参数（`keyword=&city=` 等）：必须归一化为 null，否则 JPQL 变成 `= ''` 导出 0 行 → Task 1 空串归一化测试。
- 未登录或非 ADMIN 访问 `/admin/schools/export` 必须被拦截，不能直接下载 → Task 2 安全测试。
- `categoryId` 指向已删除/不存在的分类，或学校 `categoryId` 为 null：分类列显示「未分类」，不能 NPE 或空串 → Task 1 空分类测试。
- 存量学校 `has_qrcode` 可能为 null：显示「否」，不能 NPE → Task 1 同一条测试。
- 中文文件名：`Content-Disposition` 必须 RFC 5987 编码（`filename*=UTF-8''…`），浏览器拿到正确文件名 → Task 1 首个测试。

---

### Task 1: 后端导出接口

**Files:**
- Modify: `src/main/java/com/bookstore/qrcode/controller/AdminSchoolController.java`
- Create: `src/test/java/com/bookstore/qrcode/controller/AdminSchoolExportTest.java`

**Interfaces:**
- Consumes: `SchoolRepository.search(String keyword, String city, String district, Long categoryId, Pageable pageable) -> Page<School>`；`SchoolCategoryRepository.findAllByOrderBySortOrderAscName() -> List<SchoolCategory>`；`School` 的 getter：`getSchoolId/getSchoolName/getRegionCity/getRegionDistrict/getCategoryId/getHasQrcode`。
- Produces: HTTP `GET /admin/schools/export?keyword=&city=&district=&categoryId=` → `application/vnd.openxmlformats-officedocument.spreadsheetml.sheet`。

- [ ] **Step 1: 写失败测试**

创建 `src/test/java/com/bookstore/qrcode/controller/AdminSchoolExportTest.java`：

```java
package com.bookstore.qrcode.controller;

import com.bookstore.qrcode.entity.School;
import com.bookstore.qrcode.entity.SchoolCategory;
import com.bookstore.qrcode.repository.QrAccessLogRepository;
import com.bookstore.qrcode.repository.QrCodeRepository;
import com.bookstore.qrcode.repository.SchoolCategoryRepository;
import com.bookstore.qrcode.repository.SchoolRepository;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.mock.web.MockHttpServletResponse;

import java.io.ByteArrayInputStream;
import java.util.Collections;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("学校管理导出 Excel")
class AdminSchoolExportTest {

    @Mock private SchoolRepository schoolRepository;
    @Mock private QrCodeRepository qrCodeRepository;
    @Mock private QrAccessLogRepository qrAccessLogRepository;
    @Mock private SchoolCategoryRepository categoryRepo;
    @InjectMocks private AdminSchoolController controller;

    private School school(String schoolId, String name, Long categoryId, Boolean hasQrcode) {
        return School.builder().id(1L).schoolId(schoolId).schoolName(name)
                .regionCity("临夏州").regionDistrict("东乡县")
                .categoryId(categoryId).hasQrcode(hasQrcode).deleted(false).build();
    }

    @Test
    @DisplayName("无筛选：写出表头与数据行，中文文件名编码")
    void exportWritesHeaderAndRow() throws Exception {
        when(schoolRepository.search(any(), any(), any(), any(), any()))
                .thenReturn(new PageImpl<>(List.of(school("SCH001", "东乡中学", 2L, true))));
        when(categoryRepo.findAllByOrderBySortOrderAscName())
                .thenReturn(List.of(SchoolCategory.builder().id(2L).name("小学").build()));

        MockHttpServletResponse response = new MockHttpServletResponse();
        controller.export(null, null, null, null, response);

        assertThat(response.getContentType())
                .isEqualTo("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
        assertThat(response.getHeader("Content-Disposition"))
                .contains("attachment").contains("filename*=UTF-8''").contains(".xlsx");

        try (XSSFWorkbook wb = new XSSFWorkbook(
                new ByteArrayInputStream(response.getContentAsByteArray()))) {
            Sheet sheet = wb.getSheetAt(0);
            assertThat(sheet.getRow(0).getCell(0).getStringCellValue()).isEqualTo("序号");
            assertThat(sheet.getRow(0).getCell(1).getStringCellValue()).isEqualTo("学校ID");
            assertThat(sheet.getRow(0).getCell(6).getStringCellValue()).isEqualTo("有活码");
            assertThat(sheet.getRow(1).getCell(0).getNumericCellValue()).isEqualTo(1.0);
            assertThat(sheet.getRow(1).getCell(1).getStringCellValue()).isEqualTo("SCH001");
            assertThat(sheet.getRow(1).getCell(2).getStringCellValue()).isEqualTo("东乡中学");
            assertThat(sheet.getRow(1).getCell(3).getStringCellValue()).isEqualTo("临夏州");
            assertThat(sheet.getRow(1).getCell(4).getStringCellValue()).isEqualTo("东乡县");
            assertThat(sheet.getRow(1).getCell(5).getStringCellValue()).isEqualTo("小学");
            assertThat(sheet.getRow(1).getCell(6).getStringCellValue()).isEqualTo("是");
        }
    }

    @Test
    @DisplayName("空串参数归一化为 null，不影响筛选")
    void blankParamsBecomeNull() throws Exception {
        when(schoolRepository.search(null, null, null, null, Pageable.unpaged()))
                .thenReturn(Page.empty());

        controller.export("  ", "", " ", null, new MockHttpServletResponse());

        verify(schoolRepository).search(null, null, null, null, Pageable.unpaged());
    }

    @Test
    @DisplayName("筛选条件去空格后原样传给查询")
    void filtersPassedThrough() throws Exception {
        when(schoolRepository.search("一中", "临夏州", "东乡县", 2L, Pageable.unpaged()))
                .thenReturn(Page.empty());

        controller.export(" 一中 ", "临夏州", "东乡县", 2L, new MockHttpServletResponse());

        verify(schoolRepository).search("一中", "临夏州", "东乡县", 2L, Pageable.unpaged());
    }

    @Test
    @DisplayName("分类为 null 显示未分类，hasQrcode 为 null 显示否")
    void nullCategoryAndQrcodeDisplaySafely() throws Exception {
        when(schoolRepository.search(any(), any(), any(), any(), any()))
                .thenReturn(new PageImpl<>(List.of(school("SCH002", "无名校", null, null))));
        when(categoryRepo.findAllByOrderBySortOrderAscName())
                .thenReturn(Collections.emptyList());

        MockHttpServletResponse response = new MockHttpServletResponse();
        controller.export(null, null, null, null, response);

        try (XSSFWorkbook wb = new XSSFWorkbook(
                new ByteArrayInputStream(response.getContentAsByteArray()))) {
            Sheet sheet = wb.getSheetAt(0);
            assertThat(sheet.getRow(1).getCell(5).getStringCellValue()).isEqualTo("未分类");
            assertThat(sheet.getRow(1).getCell(6).getStringCellValue()).isEqualTo("否");
        }
    }
}
```

- [ ] **Step 2: 运行测试确认失败**

Run: `./mvnw -q -Dtest=AdminSchoolExportTest test`
Expected: 编译失败，`AdminSchoolController` 没有 `export` 方法。

- [ ] **Step 3: 实现导出接口**

在 `AdminSchoolController.java` 增加 import：

```java
import jakarta.servlet.http.HttpServletResponse;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.xssf.streaming.SXSSFWorkbook;
import org.springframework.data.domain.Pageable;
import org.springframework.security.core.context.SecurityContextHolder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
```

在类中新增方法：

```java
/** 导出当前筛选条件下的未删除学校为 Excel（流式写入，不查访问日志）。 */
@GetMapping("/export")
public void export(@RequestParam(required = false) String keyword,
                   @RequestParam(required = false) String city,
                   @RequestParam(required = false) String district,
                   @RequestParam(required = false) Long categoryId,
                   HttpServletResponse response) throws Exception {
    String keywordParam = (keyword != null && !keyword.isBlank()) ? keyword.trim() : null;
    String cityParam = (city != null && !city.isBlank()) ? city.trim() : null;
    String districtParam = (district != null && !district.isBlank()) ? district.trim() : null;

    String operator = SecurityContextHolder.getContext().getAuthentication() != null
            ? SecurityContextHolder.getContext().getAuthentication().getName() : "anonymous";
    log.info("导出学校列表: operator={}, keyword={}, city={}, district={}, categoryId={}",
            operator, keywordParam, cityParam, districtParam, categoryId);

    List<School> schools = schoolRepository.search(keywordParam, cityParam, districtParam, categoryId,
            Pageable.unpaged()).getContent();
    Map<Long, String> categoryMap = new HashMap<>();
    for (SchoolCategory cat : categoryRepo.findAllByOrderBySortOrderAscName()) {
        categoryMap.put(cat.getId(), cat.getName());
    }

    String filename = "学校数据_"
            + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss")) + ".xlsx";
    String encoded = URLEncoder.encode(filename, StandardCharsets.UTF_8).replace("+", "%20");
    response.setContentType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
    response.setHeader("Content-Disposition", "attachment; filename*=UTF-8''" + encoded);

    try {
        SXSSFWorkbook wb = new SXSSFWorkbook(200);
        try {
            Sheet sheet = wb.createSheet("学校数据");
            CellStyle headerStyle = wb.createCellStyle();
            Font headerFont = wb.createFont();
            headerFont.setBold(true);
            headerStyle.setFont(headerFont);
            headerStyle.setFillForegroundColor(IndexedColors.PALE_BLUE.getIndex());
            headerStyle.setFillPattern(FillPatternType.SOLID_FOREGROUND);
            headerStyle.setAlignment(HorizontalAlignment.CENTER);

            String[] headers = {"序号", "学校ID", "学校名称", "市州", "区县", "分类", "有活码"};
            Row header = sheet.createRow(0);
            for (int i = 0; i < headers.length; i++) {
                Cell cell = header.createCell(i);
                cell.setCellValue(headers[i]);
                cell.setCellStyle(headerStyle);
            }

            int rowIdx = 1;
            for (School s : schools) {
                Row row = sheet.createRow(rowIdx);
                row.createCell(0).setCellValue(rowIdx);
                row.createCell(1).setCellValue(s.getSchoolId());
                row.createCell(2).setCellValue(s.getSchoolName());
                row.createCell(3).setCellValue(s.getRegionCity());
                row.createCell(4).setCellValue(s.getRegionDistrict());
                row.createCell(5).setCellValue(s.getCategoryId() == null
                        ? "未分类" : categoryMap.getOrDefault(s.getCategoryId(), "未分类"));
                row.createCell(6).setCellValue(Boolean.TRUE.equals(s.getHasQrcode()) ? "是" : "否");
                rowIdx++;
            }

            sheet.createFreezePane(0, 1);
            int[] widths = {6, 20, 34, 12, 14, 14, 8};
            for (int i = 0; i < widths.length; i++) {
                sheet.setColumnWidth(i, widths[i] * 256);
            }

            wb.write(response.getOutputStream());
            log.info("导出完成: {} 所学校已写入 {}", schools.size(), filename);
        } finally {
            wb.dispose();
            wb.close();
        }
    } catch (Exception e) {
        response.reset();
        response.setContentType("text/plain; charset=UTF-8");
        throw e;
    }
}
```

- [ ] **Step 4: 运行测试确认通过**

Run: `./mvnw -q -Dtest=AdminSchoolExportTest test`
Expected: `Tests run: 4, Failures: 0, Errors: 0`

- [ ] **Step 5: 提交**

```bash
git add src/main/java/com/bookstore/qrcode/controller/AdminSchoolController.java \
        src/test/java/com/bookstore/qrcode/controller/AdminSchoolExportTest.java
git commit -m "feat: 学校管理导出 Excel 接口"
```

---

### Task 2: 页面导出按钮与安全校验

**Files:**
- Modify: `src/main/resources/templates/admin/schools.html`
- Modify: `src/test/java/com/bookstore/qrcode/controller/AdminSchoolControllerRenderTest.java`

**Interfaces:**
- Consumes: Task 1 的 `GET /admin/schools/export`；model 中的 `keyword/city/district/categoryId`。
- Produces: 无（纯展示层）。

- [ ] **Step 1: 写失败测试**

在 `AdminSchoolControllerRenderTest.java` 增加两个测试（import 按需补 `MockMvcRequestBuilders.get` 已有，补 `status`、`containsString` 已有）：

```java
@Test
@WithMockUser(roles = "ADMIN")
@DisplayName("学校列表页含导出 Excel 链接，并携带当前筛选值")
void schoolsPageHasExportLink() throws Exception {
    when(schoolRepository.search(any(), any(), any(), any(), any())).thenReturn(Page.<School>empty());
    when(qrAccessLogRepository.findSchoolAccessStats()).thenReturn(Collections.emptyList());
    when(categoryRepo.findAllByOrderBySortOrderAscName()).thenReturn(Collections.emptyList());
    when(schoolRepository.findDistinctCities()).thenReturn(Collections.emptyList());

    mockMvc.perform(get("/admin/schools").param("city", "临夏州"))
            .andExpect(status().isOk())
            .andExpect(content().string(containsString("/admin/schools/export")))
            .andExpect(content().string(containsString("city=")));
}

@Test
@DisplayName("未登录访问导出接口被重定向到登录页")
void exportRequiresLogin() throws Exception {
    mockMvc.perform(get("/admin/schools/export"))
            .andExpect(status().is3xxRedirection());
}

@Test
@WithMockUser(roles = "USER")
@DisplayName("非 ADMIN 访问导出接口返回 403")
void exportRequiresAdminRole() throws Exception {
    mockMvc.perform(get("/admin/schools/export"))
            .andExpect(status().isForbidden());
}
```

- [ ] **Step 2: 运行测试确认失败**

Run: `./mvnw -q -Dtest=AdminSchoolControllerRenderTest test`
Expected: `schoolsPageHasExportLink` 失败（页面无 `/admin/schools/export`）；安全两条应已通过（SecurityConfig 已覆盖）——若安全用例失败，先停下报告，不要改 SecurityConfig。

- [ ] **Step 3: 加导出链接**

在 `admin/schools.html` 的筛选表单里，「搜索」按钮与「🔄 重置」链接之后加：

```html
<a th:href="@{/admin/schools/export(keyword=${keyword},city=${city},district=${district},categoryId=${categoryId})}"
   class="btn btn-sm btn-outline-success ms-1">
    📥 导出 Excel
</a>
```

- [ ] **Step 4: 运行测试确认通过**

Run: `./mvnw -q -Dtest=AdminSchoolControllerRenderTest,AdminSchoolExportTest test`
Expected: 全部通过。

- [ ] **Step 5: 提交**

```bash
git add src/main/resources/templates/admin/schools.html \
        src/test/java/com/bookstore/qrcode/controller/AdminSchoolControllerRenderTest.java
git commit -m "feat: 学校管理页加导出 Excel 按钮"
```

---

## 交付说明

- 部署由用户自行执行（`deploy/deploy.sh` 与重启不在本计划内）。
- 上线后手工核对：学校管理页按市州筛选 → 点「导出 Excel」→ 用 Excel 打开，确认行数与列表筛选结果一致、分类中文不乱码、文件名中文正常。
