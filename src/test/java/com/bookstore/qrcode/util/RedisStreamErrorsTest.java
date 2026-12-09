package com.bookstore.qrcode.util;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.stream.ReadOffset;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.core.StreamOperations;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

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

    @Test
    @DisplayName("建组成功后删除占位消息")
    @SuppressWarnings("unchecked")
    void 建组成功后删除占位() {
        StreamOperations<String, Object, Object> ops = mock(StreamOperations.class);
        RecordId initId = RecordId.of("1-0");
        when(ops.add("k", Map.of("_init", "1"))).thenReturn(initId);

        RedisStreamErrors.createGroupIfMissing(ops, "k", "g");

        verify(ops).createGroup("k", ReadOffset.from("0-0"), "g");
        verify(ops).delete("k", initId);
    }

    @Test
    @DisplayName("消费组已被对端节点创建（BUSYGROUP）时仍删除占位且不抛异常")
    @SuppressWarnings("unchecked")
    void BUSYGROUP仍删除占位() {
        StreamOperations<String, Object, Object> ops = mock(StreamOperations.class);
        RecordId initId = RecordId.of("2-0");
        when(ops.add("k", Map.of("_init", "1"))).thenReturn(initId);
        when(ops.createGroup(eq("k"), eq(ReadOffset.from("0-0")), eq("g")))
            .thenThrow(new RuntimeException("Error in execution",
                new IllegalStateException("BUSYGROUP Consumer Group name already exists")));

        RedisStreamErrors.createGroupIfMissing(ops, "k", "g");

        verify(ops).delete("k", initId);
    }

    @Test
    @DisplayName("建组遇到非 BUSYGROUP 异常时抛出让调用方记录，占位仍被删除")
    @SuppressWarnings("unchecked")
    void 其他异常抛出但占位清理() {
        StreamOperations<String, Object, Object> ops = mock(StreamOperations.class);
        RecordId initId = RecordId.of("3-0");
        when(ops.add("k", Map.of("_init", "1"))).thenReturn(initId);
        when(ops.createGroup(eq("k"), any(ReadOffset.class), eq("g")))
            .thenThrow(new RuntimeException("connection lost"));

        assertThatThrownBy(() -> RedisStreamErrors.createGroupIfMissing(ops, "k", "g"))
            .hasMessageContaining("connection lost");
        verify(ops).delete("k", initId);
    }

    @Test
    @DisplayName("占位消息写入失败时不会再调用删除")
    @SuppressWarnings("unchecked")
    void 占位写入失败则不删除() {
        StreamOperations<String, Object, Object> ops = mock(StreamOperations.class);
        when(ops.add("k", Map.of("_init", "1")))
            .thenThrow(new RuntimeException("write error"));

        assertThatThrownBy(() -> RedisStreamErrors.createGroupIfMissing(ops, "k", "g"))
            .hasMessageContaining("write error");
        verify(ops, never()).delete(eq("k"), any(RecordId.class));
        verify(ops, never()).createGroup(any(), any(ReadOffset.class), any());
    }
}
