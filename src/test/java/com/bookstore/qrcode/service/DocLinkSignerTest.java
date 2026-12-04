package com.bookstore.qrcode.service;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class DocLinkSignerTest {

    private final DocLinkSigner signer = new DocLinkSigner("test-secret");

    @Test
    void 签名可验证() {
        assertThat(signer.verify(1L, 2L, signer.sign(1L, 2L))).isTrue();
    }

    @Test
    void 篡改客户ID被拒() {
        assertThat(signer.verify(1L, 3L, signer.sign(1L, 2L))).isFalse();
    }

    @Test
    void 篡改活码被拒() {
        assertThat(signer.verify(9L, 2L, signer.sign(1L, 2L))).isFalse();
    }

    @Test
    void 空签名被拒() {
        assertThat(signer.verify(1L, 2L, null)).isFalse();
        assertThat(signer.verify(1L, 2L, "")).isFalse();
    }

    @Test
    void 中文姓名全角空格规范化() {
        assertThat(DocNameNormalizer.normalize(" 张　三 ")).isEqualTo("张三");
        assertThat(DocNameNormalizer.normalize("ＡＢＣ")).isEqualTo("ABC");
    }
}
