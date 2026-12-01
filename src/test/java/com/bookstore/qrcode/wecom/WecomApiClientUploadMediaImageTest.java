package com.bookstore.qrcode.wecom;

import com.bookstore.qrcode.config.WecomConfig;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

import java.lang.reflect.Field;
import java.time.Instant;

import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * 验证 {@link WecomApiClient#uploadMediaImage(byte[], String)} 以 multipart/form-data
 * 形式上传图片素材，并返回企微 {@code media_id}；非零 errcode 走现有异常分类。
 */
class WecomApiClientUploadMediaImageTest {

    private WecomApiClient client;
    private MockRestServiceServer server;

    @BeforeEach
    void setUp() throws Exception {
        WecomConfig config = new WecomConfig();
        config.setCorpId("test_corp");
        config.setCorpSecret("test_secret");
        // 预置未过期的 access_token，避免 gettoken 触发额外的 HTTP 调用
        config.setAccessToken("test_token");
        config.setAccessTokenExpireAt(Instant.now().getEpochSecond() + 300);

        client = createClient(config);

        // 读取客户端内部 restTemplate 并绑定 mock，使上传走 mock 而非真实网络
        Field rtField = WecomApiClient.class.getDeclaredField("restTemplate");
        rtField.setAccessible(true);
        RestTemplate restTemplate = (RestTemplate) rtField.get(client);
        server = MockRestServiceServer.createServer(restTemplate);
    }

    @Test
    @DisplayName("以 multipart 上传图片并返回 media_id")
    void uploadsImageAsMultipartAndReturnsMediaId() {
        server.expect(requestTo(
                "https://qyapi.weixin.qq.com/cgi-bin/media/upload?access_token=test_token&type=image"))
            .andExpect(header("Content-Type", containsString("multipart/form-data")))
            .andExpect(content().string(allOf(
                containsString("name=\"media\""),
                containsString("filename=\"cover.jpg\""))))
            .andRespond(withSuccess(
                "{\"errcode\":0,\"media_id\":\"MEDIA1\",\"type\":\"image\"}",
                MediaType.APPLICATION_JSON));

        assertEquals("MEDIA1", client.uploadMediaImage("img".getBytes(), "cover.jpg"));
        server.verify();
    }

    @Test
    @DisplayName("非零 errcode 抛出 WecomPermanentException")
    void nonZeroErrcodeThrows() {
        server.expect(requestTo(
                "https://qyapi.weixin.qq.com/cgi-bin/media/upload?access_token=test_token&type=image"))
            .andRespond(withSuccess(
                "{\"errcode\":40004,\"errmsg\":\"invalid media type\"}",
                MediaType.APPLICATION_JSON));

        assertThrows(WecomPermanentException.class,
            () -> client.uploadMediaImage("img".getBytes(), "cover.jpg"));
    }

    private WecomApiClient createClient(WecomConfig c) throws Exception {
        java.lang.reflect.Constructor<WecomApiClient> ctor =
            WecomApiClient.class.getDeclaredConstructor(
                WecomConfig.class, int.class, int.class, RestTemplateBuilder.class, ObjectMapper.class);
        ctor.setAccessible(true);
        return ctor.newInstance(c, 3, 10, new RestTemplateBuilder(), new ObjectMapper());
    }
}
