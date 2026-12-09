package com.bookstore.qrcode.util;

/**
 * Redis Stream 异常判定。
 *
 * <p>Spring Data Redis 把 NOGROUP 包在 {@code RedisSystemException} 的 cause 里，
 * 外层 message 只有「Error in execution」，只看外层会漏判。</p>
 */
public final class RedisStreamErrors {

    private RedisStreamErrors() {}

    /** 沿 cause 链判断异常是否表示消费组不存在（需重建）。 */
    public static boolean isNoGroup(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t.getMessage() != null && t.getMessage().contains("NOGROUP")) {
                return true;
            }
        }
        return false;
    }
}
