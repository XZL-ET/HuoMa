package com.bookstore.qrcode.util;

import org.springframework.data.redis.connection.stream.ReadOffset;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.core.StreamOperations;

import java.util.Map;

/**
 * Redis Stream 消费组判定与重建。
 *
 * <p>Spring Data Redis 把 NOGROUP / BUSYGROUP 包在 {@code RedisSystemException}
 * 的 cause 里，外层 message 只有「Error in execution」，只看外层会漏判。</p>
 */
public final class RedisStreamErrors {

    private RedisStreamErrors() {}

    /** 沿 cause 链判断异常是否表示消费组不存在（需重建）。 */
    public static boolean isNoGroup(Throwable e) {
        return causeChainContains(e, "NOGROUP");
    }

    /**
     * 消费组缺失时重建：先写占位消息保证 Stream 存在（Redis 7.0 前 XGROUP CREATE
     * 要求），建组后用 XDEL 精确删除占位，避免 trim(0) 误删合法消息。
     *
     * <p>占位删除放在 finally：对端节点已建组（BUSYGROUP）或建组失败时也不会残留。
     * BUSYGROUP 视为成功；其他异常抛给调用方记录。</p>
     */
    public static void createGroupIfMissing(StreamOperations<String, Object, Object> ops,
                                            String streamKey, String consumerGroup) {
        RecordId initId = null;
        try {
            initId = ops.add(streamKey, Map.of("_init", "1"));
            try {
                ops.createGroup(streamKey, ReadOffset.from("0-0"), consumerGroup);
            } catch (RuntimeException e) {
                if (!causeChainContains(e, "BUSYGROUP")) {
                    throw e;
                }
            }
        } finally {
            if (initId != null) {
                try {
                    ops.delete(streamKey, initId);
                } catch (Exception ignored) {
                }
            }
        }
    }

    private static boolean causeChainContains(Throwable e, String text) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t.getMessage() != null && t.getMessage().contains(text)) {
                return true;
            }
        }
        return false;
    }
}
