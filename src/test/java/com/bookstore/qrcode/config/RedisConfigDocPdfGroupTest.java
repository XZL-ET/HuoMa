package com.bookstore.qrcode.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.stream.ReadOffset;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.core.StreamOperations;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.util.Map;

import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@DisplayName("文书 PDF 消费组启动初始化")
class RedisConfigDocPdfGroupTest {

    @Test
    @DisplayName("启动时创建 doc:pdf:stream 的消费组")
    @SuppressWarnings("unchecked")
    void 启动时创建DOCPDF消费组() {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        StreamOperations<String, Object, Object> streamOps = mock(StreamOperations.class);
        when(redisTemplate.opsForStream()).thenReturn(streamOps);
        RecordId initId = RecordId.of("1-0");
        when(streamOps.add(eq(RedisConfig.DOCPDF_STREAM_KEY), eq(Map.of("_init", "1"))))
            .thenReturn(initId);

        new RedisConfig().docpdfConsumerGroup(redisTemplate);

        verify(streamOps).createGroup(RedisConfig.DOCPDF_STREAM_KEY,
            ReadOffset.from("0-0"), RedisConfig.DOCPDF_CONSUMER_GROUP);
        verify(streamOps).delete(RedisConfig.DOCPDF_STREAM_KEY, initId);
    }
}
