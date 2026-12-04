package com.bookstore.qrcode.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * 家长文书链接签名器。
 *
 * <p>签名算法：{@code HMAC-SHA256(secret, qrCodeId + ":" + customerId)}，结果使用
 * Base64 URL 编码并去除 {@code =} 填充。校验使用 {@link MessageDigest#isEqual} 常量时间比较。
 *
 * <p>密钥来自配置 {@code app.doc.link-secret}；为空时随机生成 32 字节密钥并 WARN，
 * 此时应用重启后旧链接全部失效。
 */
@Slf4j
@Service
public class DocLinkSigner {

    private static final String ALGORITHM = "HmacSHA256";
    private static final int RANDOM_KEY_BYTES = 32;

    private final SecretKeySpec key;

    public DocLinkSigner(@Value("${app.doc.link-secret:}") String secret) {
        if (secret == null || secret.isBlank()) {
            byte[] random = new byte[RANDOM_KEY_BYTES];
            new SecureRandom().nextBytes(random);
            secret = Base64.getEncoder().encodeToString(random);
            log.warn("app.doc.link-secret 未配置，已随机生成密钥；应用重启后旧文书链接将失效，请在生产配置固定密钥");
        }
        this.key = new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), ALGORITHM);
    }

    /** 生成签名（Base64 URL 无填充）。 */
    public String sign(Long qrCodeId, Long customerId) {
        if (qrCodeId == null || customerId == null) {
            throw new IllegalArgumentException("sign 需要 qrCodeId 与 customerId 均非空");
        }
        try {
            Mac mac = Mac.getInstance(ALGORITHM);
            mac.init(key);
            byte[] raw = mac.doFinal(payload(qrCodeId, customerId).getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        } catch (NoSuchAlgorithmException | java.security.InvalidKeyException e) {
            throw new IllegalStateException("HMAC-SHA256 签名不可用", e);
        }
    }

    /** 校验签名。任一参数为 null、签名为空或校验异常一律返回 false，绝不抛出。 */
    public boolean verify(Long qrCodeId, Long customerId, String sig) {
        if (qrCodeId == null || customerId == null || sig == null || sig.isEmpty()) {
            return false;
        }
        try {
            String expected = sign(qrCodeId, customerId);
            return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                sig.getBytes(StandardCharsets.UTF_8));
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static String payload(Long qrCodeId, Long customerId) {
        return qrCodeId + ":" + customerId;
    }
}
