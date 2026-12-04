package com.bookstore.qrcode.service;

import com.bookstore.qrcode.entity.SystemConfig;
import com.bookstore.qrcode.repository.SystemConfigRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Optional;

/**
 * 「本学期」区间解析器。
 *
 * <p>优先读取系统配置 {@code doc.semester.start} / {@code doc.semester.end}
 * （值格式 {@code yyyy-MM-dd}）；两项都存在且可解析时直接返回配置区间，
 * 由运营每学期手工维护。</p>
 *
 * <p>任一项缺失或格式非法时，回退到自然半年规则：1–6 月为 1/1–6/30，
 * 7–12 月为 7/1–12/31（按传入的 {@code today} 判定）。</p>
 *
 * @author Bookstore Dev
 * @since 2026-12-04
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DocSemesterResolver {

    static final String KEY_START = "doc.semester.start";
    static final String KEY_END = "doc.semester.end";

    private final SystemConfigRepository systemConfigRepository;

    /** 学期区间，闭区间。 */
    public record DateRange(LocalDate from, LocalDate to) {
    }

    /** 解析当前学期区间；配置缺失/非法时按自然半年回退。 */
    public DateRange currentSemester(LocalDate today) {
        LocalDate date = today == null ? LocalDate.now() : today;
        LocalDate configuredStart = parseConfig(KEY_START);
        LocalDate configuredEnd = parseConfig(KEY_END);
        if (configuredStart != null && configuredEnd != null
            && !configuredStart.isAfter(configuredEnd)) {
            return new DateRange(configuredStart, configuredEnd);
        }
        return naturalHalfYear(date);
    }

    private LocalDate parseConfig(String key) {
        Optional<SystemConfig> config = systemConfigRepository.findByConfigKey(key);
        if (config == null || config.isEmpty()) {
            return null;
        }
        String value = config.get().getConfigValue();
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(value.trim());
        } catch (DateTimeParseException e) {
            log.warn("学期配置格式非法: key={}, value={}", key, value);
            return null;
        }
    }

    private static DateRange naturalHalfYear(LocalDate today) {
        if (today.getMonthValue() <= 6) {
            return new DateRange(LocalDate.of(today.getYear(), 1, 1),
                LocalDate.of(today.getYear(), 6, 30));
        }
        return new DateRange(LocalDate.of(today.getYear(), 7, 1),
            LocalDate.of(today.getYear(), 12, 31));
    }
}
