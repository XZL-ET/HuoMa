package com.bookstore.qrcode.util;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Redis Stream 消费组缺失识别")
class RedisStreamErrorsTest {

    @Test
    @DisplayName("Spring 外层包装的 NOGROUP 也能识别")
    void 包装异常里的NOGROUP可识别() {
        RuntimeException wrapped = new RuntimeException("Error in execution",
            new IllegalStateException("NOGROUP No such key 'callback:stream' or consumer group 'g'"));

        assertThat(RedisStreamErrors.isNoGroup(wrapped)).isTrue();
    }

    @Test
    @DisplayName("非 NOGROUP 异常返回 false")
    void 普通异常不识别() {
        assertThat(RedisStreamErrors.isNoGroup(new RuntimeException("boom"))).isFalse();
    }

    @Test
    @DisplayName("null 异常安全返回 false")
    void null安全() {
        assertThat(RedisStreamErrors.isNoGroup(null)).isFalse();
    }
}
