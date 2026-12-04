package com.bookstore.qrcode.service;

import com.bookstore.qrcode.entity.DocRegionConfig;
import com.bookstore.qrcode.entity.DocTemplate;
import com.bookstore.qrcode.entity.QrCode;
import com.bookstore.qrcode.repository.DocTemplateRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

/**
 * DocRoutingService 用例：启用地区生成带签名文书卡、未启用为空、模板文案覆盖默认、URL 拼接。
 */
@ExtendWith(MockitoExtension.class)
class DocRoutingServiceTest {

    private static final String BASE_URL = "https://huoma.gsxhsd.com";

    @Mock private DocRegionConfigService regionConfigService;
    @Mock private DocTemplateRepository templateRepo;
    @Mock private DocLinkSigner signer;

    private DocRoutingService service;

    @BeforeEach
    void setUp() {
        service = new DocRoutingService(regionConfigService, templateRepo, signer, BASE_URL);
    }

    private static QrCode qr() {
        return QrCode.builder().id(1L).schoolName("城关一小").schoolId("s1")
            .regionCity("兰州市").regionDistrict("城关区").build();
    }

    private static DocRegionConfig region() {
        return DocRegionConfig.builder().id(5L).regionCity("兰州市").regionDistrict("城关区")
            .templateId(9L).enabled(true).build();
    }

    private static DocTemplate template(String cardTitle, String cardDesc, String cardPicUrl) {
        return DocTemplate.builder().id(9L).name("意向确认单").title("教辅材料自愿购买确认书")
            .schemaJson("{\"sections\":[]}")
            .cardTitle(cardTitle).cardDesc(cardDesc).cardPicUrl(cardPicUrl).build();
    }

    @Test
    @DisplayName("启用地区返回带签名的文书卡，文案取默认")
    void 启用地区返回带签名的文书卡() {
        when(regionConfigService.findEnabled("兰州市", "城关区")).thenReturn(Optional.of(region()));
        when(templateRepo.findById(9L)).thenReturn(Optional.of(template(null, null, null)));
        when(signer.sign(1L, 2L)).thenReturn("SIG");

        var card = service.findCard(qr(), 2L).orElseThrow();

        assertThat(card.url()).startsWith("https://huoma.gsxhsd.com/doc/1?c=2&sig=");
        assertThat(card.url()).endsWith("sig=SIG");
        assertThat(card.title()).isEqualTo("请签署意向确认单");
        assertThat(card.desc()).isEqualTo("请点击阅读政策并完成签字");
        assertThat(card.picUrl()).isNull();
    }

    @Test
    @DisplayName("未启用地区返回空")
    void 未启用返回空() {
        when(regionConfigService.findEnabled("兰州市", "城关区")).thenReturn(Optional.empty());

        assertThat(service.findCard(qr(), 2L)).isEmpty();
    }

    @Test
    @DisplayName("模板卡标题/描述/图片覆盖默认")
    void 模板卡文案覆盖默认() {
        when(regionConfigService.findEnabled("兰州市", "城关区")).thenReturn(Optional.of(region()));
        when(templateRepo.findById(9L)).thenReturn(Optional.of(
            template("请阅读并签署", "请核对信息后签字", "/uploads/doc/card.png")));
        when(signer.sign(1L, 2L)).thenReturn("SIG");

        var card = service.findCard(qr(), 2L).orElseThrow();

        assertThat(card.title()).isEqualTo("请阅读并签署");
        assertThat(card.desc()).isEqualTo("请核对信息后签字");
        assertThat(card.picUrl()).isEqualTo("/uploads/doc/card.png");
    }

    @Test
    @DisplayName("baseUrl 末尾斜杠不产生双斜杠")
    void baseUrl尾斜杠不产生双斜杠() {
        DocRoutingService trailingSlashService = new DocRoutingService(
            regionConfigService, templateRepo, signer, BASE_URL + "/");
        when(regionConfigService.findEnabled("兰州市", "城关区")).thenReturn(Optional.of(region()));
        when(templateRepo.findById(9L)).thenReturn(Optional.of(template(null, null, null)));
        when(signer.sign(1L, 2L)).thenReturn("SIG");

        assertThat(trailingSlashService.findCard(qr(), 2L).orElseThrow().url())
            .isEqualTo("https://huoma.gsxhsd.com/doc/1?c=2&sig=SIG");
    }

    @Test
    @DisplayName("缺少 customerId 或活码为空返回空")
    void 缺少关键参数返回空() {
        assertThat(service.findCard(null, 2L)).isEmpty();
        assertThat(service.findCard(qr(), null)).isEmpty();
    }
}
