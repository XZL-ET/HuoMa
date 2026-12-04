package com.bookstore.qrcode.service;

import com.bookstore.qrcode.entity.SystemConfig;
import com.bookstore.qrcode.repository.SystemConfigRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDate;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/**
 * {@link DocSemesterResolver} 单元测试：自然半年回退与 system_config 读取。
 *
 * @author Bookstore Dev
 * @since 2026-12-04
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("DocSemesterResolver 学期区间解析")
class DocSemesterResolverTest {

    @Mock
    private SystemConfigRepository systemConfigRepository;

    private DocSemesterResolver resolver;

    @BeforeEach
    void setUp() {
        resolver = new DocSemesterResolver(systemConfigRepository);
    }

    private SystemConfig config(String key, String value) {
        return SystemConfig.builder().configKey(key).configValue(value).build();
    }

    @Test
    @DisplayName("未配置时上半年按自然半年")
    void 未配置时上半年按自然半年() {
        when(systemConfigRepository.findByConfigKey(anyString())).thenReturn(Optional.empty());

        DocSemesterResolver.DateRange range = resolver.currentSemester(LocalDate.of(2026, 3, 1));

        assertThat(range).isEqualTo(new DocSemesterResolver.DateRange(
            LocalDate.of(2026, 1, 1), LocalDate.of(2026, 6, 30)));
    }

    @Test
    @DisplayName("未配置时下半年按自然半年")
    void 未配置时下半年按自然半年() {
        when(systemConfigRepository.findByConfigKey(anyString())).thenReturn(Optional.empty());

        DocSemesterResolver.DateRange range = resolver.currentSemester(LocalDate.of(2026, 9, 1));

        assertThat(range).isEqualTo(new DocSemesterResolver.DateRange(
            LocalDate.of(2026, 7, 1), LocalDate.of(2026, 12, 31)));
    }

    @Test
    @DisplayName("读取 system_config 中的学期区间")
    void 读取system_config() {
        when(systemConfigRepository.findByConfigKey("doc.semester.start"))
            .thenReturn(Optional.of(config("doc.semester.start", "2026-02-20")));
        when(systemConfigRepository.findByConfigKey("doc.semester.end"))
            .thenReturn(Optional.of(config("doc.semester.end", "2026-07-10")));

        DocSemesterResolver.DateRange range = resolver.currentSemester(LocalDate.of(2026, 3, 1));

        assertThat(range).isEqualTo(new DocSemesterResolver.DateRange(
            LocalDate.of(2026, 2, 20), LocalDate.of(2026, 7, 10)));
    }
}
