package com.bookstore.qrcode.dto;

import java.time.LocalDate;

/**
 * 文书统计/明细筛选条件。
 *
 * <p>全部字段可空；空值表示不限制该维度。{@code from}/{@code to} 为闭区间日期，
 * 由 {@code DocStatsService} 转成半开区间查询（{@code submittedAt >= from 0点} 且
 * {@code submittedAt < (to+1) 0点}）。若 {@code from > to}，服务层会先交换。</p>
 *
 * @param city      市州
 * @param district  区县
 * @param school    学校名
 * @param grade     年级
 * @param className 班级
 * @param from      起始日期（含），可空
 * @param to        结束日期（含），可空
 * @author Bookstore Dev
 * @since 2026-12-04
 */
public record DocStatsFilter(String city, String district, String school, String grade,
                             String className, LocalDate from, LocalDate to) {
}
