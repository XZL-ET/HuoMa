package com.bookstore.qrcode.dto;

import java.util.Map;

/**
 * 家长端文书提交请求。
 *
 * <p>{@code fieldData} 携带非标准字段答案及 {@code date:{s}:{b}} / {@code consent:{s}:{b}}
 * 等内部键；{@code consent} 为按 schema 块校验的勾选状态。学校维度仅作参考：
 * 学校级活码会被忽略，县区码必须解析出真实学校，联盟码必须在分组 schoolList 内。</p>
 *
 * @author Bookstore Dev
 * @since 2026-12-04
 */
public record DocSubmitRequest(Long qrCodeId,
                               Long customerId,
                               String sig,
                               String schoolId,
                               String schoolName,
                               Map<String, Object> fieldData,
                               String signatureDataUrl,
                               Map<String, Boolean> consent) {
}
