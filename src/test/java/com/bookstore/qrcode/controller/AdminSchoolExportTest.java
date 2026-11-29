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

import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.WriteListener;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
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
        String disposition = response.getHeader("Content-Disposition");
        assertThat(disposition).contains("attachment").contains("filename*=UTF-8''").contains(".xlsx");
        String encodedName = disposition.substring(disposition.indexOf("UTF-8''") + "UTF-8''".length());
        assertThat(URLDecoder.decode(encodedName, StandardCharsets.UTF_8))
                .startsWith("学校数据_").endsWith(".xlsx");
        verify(qrAccessLogRepository, never()).findSchoolAccessStats();

        try (XSSFWorkbook wb = new XSSFWorkbook(
                new ByteArrayInputStream(response.getContentAsByteArray()))) {
            Sheet sheet = wb.getSheetAt(0);
            assertThat(sheet.getLastRowNum()).isEqualTo(1);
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

    @Test
    @DisplayName("分类ID指向不存在的分类时显示未分类")
    void orphanCategoryIdFallsBackToUncategorized() throws Exception {
        when(schoolRepository.search(any(), any(), any(), any(), any()))
                .thenReturn(new PageImpl<>(List.of(school("SCH003", "孤儿分类校", 999L, false))));
        when(categoryRepo.findAllByOrderBySortOrderAscName())
                .thenReturn(Collections.emptyList());

        MockHttpServletResponse response = new MockHttpServletResponse();
        controller.export(null, null, null, null, response);

        try (XSSFWorkbook wb = new XSSFWorkbook(
                new ByteArrayInputStream(response.getContentAsByteArray()))) {
            Sheet sheet = wb.getSheetAt(0);
            assertThat(sheet.getRow(1).getCell(5).getStringCellValue()).isEqualTo("未分类");
        }
    }

    @Test
    @DisplayName("响应已提交后写失败：抛原始异常，不被 reset 掩盖")
    void writeFailureAfterCommitPropagatesOriginalException() {
        when(schoolRepository.search(any(), any(), any(), any(), any())).thenReturn(Page.empty());
        when(categoryRepo.findAllByOrderBySortOrderAscName()).thenReturn(Collections.emptyList());

        assertThatThrownBy(() -> controller.export(null, null, null, null,
                new CommittedFailingResponse()))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("client aborted");
    }

    /** 模拟真实容器：已提交后 reset() 抛 IllegalStateException，输出流写失败。 */
    private static class CommittedFailingResponse extends MockHttpServletResponse {
        @Override
        public boolean isCommitted() {
            return true;
        }

        @Override
        public void reset() {
            throw new IllegalStateException("Cannot call reset() after the response has been committed");
        }

        @Override
        public ServletOutputStream getOutputStream() {
            return new ServletOutputStream() {
                @Override
                public boolean isReady() {
                    return true;
                }

                @Override
                public void setWriteListener(WriteListener writeListener) {
                }

                @Override
                public void write(int b) throws IOException {
                    throw new IOException("client aborted");
                }
            };
        }
    }
}
