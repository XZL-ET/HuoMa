package com.bookstore.qrcode.service;

import java.text.Normalizer;

/**
 * 学生姓名规范化，用于去重键与统计。
 *
 * <p>先做 Unicode NFKC 归一化（全角字母/数字转半角），再删除全部空白；Java 默认正则
 * 中 {@code \s} 不匹配全角空格 U+3000，故显式并入。
 */
public final class DocNameNormalizer {

    private DocNameNormalizer() {
    }

    /** 规范化姓名；null 原样返回。 */
    public static String normalize(String raw) {
        if (raw == null) {
            return null;
        }
        return Normalizer.normalize(raw, Normalizer.Form.NFKC)
            .replaceAll("[\\s\\u3000]+", "");
    }
}
