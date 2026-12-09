package com.bookstore.qrcode.service;

import com.bookstore.qrcode.entity.RegionWelcomeConfig;
import com.bookstore.qrcode.repository.RegionWelcomeConfigRepository;
import com.bookstore.qrcode.repository.RegionWelcomeConfigSchoolRepository;
import com.bookstore.qrcode.wecom.WecomApiClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

/**
 * RegionWelcomeConfigService 发送查询 / 附件构造 / 素材状态 / 保温测试。
 *
 * @author Bookstore Dev
 * @since 2026-12-01
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("RegionWelcomeConfigService 发送与素材")
class RegionWelcomeConfigServiceSendTest {

    private static final String CITY = "佛山市";
    private static final String DISTRICT = "禅城区";

    @Mock private RegionWelcomeConfigRepository repo;
    @Mock private RegionWelcomeConfigSchoolRepository linkRepo;
    @Mock private FileStorageService storage;
    @Mock private WecomApiClient wecomApi;

    @InjectMocks private RegionWelcomeConfigService service;

    private RegionWelcomeConfig cfg;
    private RegionWelcomeConfig staleCfg;
    private RegionWelcomeConfig freshCfg;

    @BeforeEach
    void setUp() {
        cfg = RegionWelcomeConfig.builder()
            .id(1L).regionCity(CITY).regionDistrict(DISTRICT)
            .mpAppid("wx-test").mpPage("pages/index/index").mpTitle("卡片")
            .mpPicMediaId("MEDIA1").mpCoverKey("mp-covers/c.jpg")
            .mpMediaUploadedAt(LocalDateTime.now().minusHours(1))
            .enabled(true).build();

        staleCfg = RegionWelcomeConfig.builder()
            .id(2L).regionCity(CITY).regionDistrict(DISTRICT)
            .mpAppid("wx-test").mpPage("pages/index/index").mpTitle("卡片")
            .mpPicMediaId("STALE").mpCoverKey("mp-covers/stale.jpg")
            .mpMediaUploadedAt(LocalDateTime.now().minusDays(3))
            .enabled(true).build();

        freshCfg = RegionWelcomeConfig.builder()
            .id(3L).regionCity(CITY).regionDistrict(DISTRICT)
            .mpAppid("wx-test").mpPage("pages/index/index").mpTitle("卡片")
            .mpPicMediaId("FRESH").mpCoverKey("mp-covers/fresh.jpg")
            .mpMediaUploadedAt(LocalDateTime.now().minusHours(1))
            .enabled(true).build();
    }

    // ==================== resolve ====================

    @Test
    @DisplayName("resolve — 学校专属配置覆盖区县通用，卡取学校那条")
    void resolvePrefersSchoolRow() {
        RegionWelcomeConfig school = RegionWelcomeConfig.builder()
            .id(20L).regionCity(CITY).regionDistrict(DISTRICT)
            .welcomeText("A校欢迎").enabled(true).build();
        RegionWelcomeConfig district = RegionWelcomeConfig.builder()
            .id(21L).regionCity(CITY).regionDistrict(DISTRICT)
            .welcomeText("区县欢迎").mpAppid("wx-x").build();
        when(repo.findEnabledBySchoolId("SCH-A")).thenReturn(List.of(school));
        when(repo.findDistrictGenericEnabled(CITY, DISTRICT)).thenReturn(List.of(district));

        var r = service.resolve(CITY, DISTRICT, "SCH-A").orElseThrow();
        assertSame(school, r.cardConfig());
        assertEquals("A校欢迎", r.welcomeText());
    }

    @Test
    @DisplayName("resolve — 学校配置文案留空回退区县文案")
    void resolveSchoolBlankTextFallsBackToDistrictText() {
        RegionWelcomeConfig school = RegionWelcomeConfig.builder()
            .id(22L).regionCity(CITY).regionDistrict(DISTRICT).enabled(true).build();
        RegionWelcomeConfig district = RegionWelcomeConfig.builder()
            .id(23L).regionCity(CITY).regionDistrict(DISTRICT).welcomeText("区县欢迎").build();
        when(repo.findEnabledBySchoolId("SCH-A")).thenReturn(List.of(school));
        when(repo.findDistrictGenericEnabled(CITY, DISTRICT)).thenReturn(List.of(district));

        assertEquals("区县欢迎", service.resolve(CITY, DISTRICT, "SCH-A").orElseThrow().welcomeText());
    }

    @Test
    @DisplayName("resolve — 无 schoolId 时回退区县通用")
    void resolveWithoutSchoolIdUsesDistrictRow() {
        RegionWelcomeConfig district = RegionWelcomeConfig.builder()
            .id(24L).regionCity(CITY).regionDistrict(DISTRICT).welcomeText("区县欢迎").build();
        when(repo.findDistrictGenericEnabled(CITY, DISTRICT)).thenReturn(List.of(district));

        var r = service.resolve(" 佛山市 ", "禅城区 ", null).orElseThrow();
        assertSame(district, r.cardConfig());
        verify(repo, never()).findEnabledBySchoolId(any());
    }

    @Test
    @DisplayName("resolve — 空入参不查库")
    void resolveBlankInputSkips() {
        assertTrue(service.resolve("  ", DISTRICT, "SCH-A").isEmpty());
        verifyNoInteractions(repo);
    }

    @Test
    @DisplayName("resolve — 仓储异常返回 empty 不冒泡")
    void resolveRepositoryExceptionReturnsEmpty() {
        when(repo.findDistrictGenericEnabled(CITY, DISTRICT))
            .thenThrow(new RuntimeException("db down"));
        assertTrue(service.resolve(CITY, DISTRICT, "SCH-A").isEmpty());
    }

    @Test
    @DisplayName("resolve — 学校改地区后仍按 schoolId 命中该校配置")
    void resolveMatchesSchoolBySchoolIdRegardlessOfDistrict() {
        RegionWelcomeConfig school = RegionWelcomeConfig.builder()
            .id(25L).regionCity("佛山市").regionDistrict("禅城区")
            .welcomeText("A校文案").enabled(true).build();
        when(repo.findEnabledBySchoolId("SCH-A")).thenReturn(List.of(school));
        // 活码已改到南海区，该区县无通用配置
        when(repo.findDistrictGenericEnabled("佛山市", "南海区")).thenReturn(List.of());

        var r = service.resolve("佛山市", "南海区", "SCH-A").orElseThrow();
        assertSame(school, r.cardConfig());
        assertEquals("A校文案", r.welcomeText());
    }

    // ==================== buildMiniProgramAttachment ====================

    @Test
    void attachmentIsSkippedWhenMediaOlderThanThreeDays() {
        cfg.setMpMediaUploadedAt(LocalDateTime.now().minusDays(3).minusHours(1));
        assertNull(service.buildMiniProgramAttachment(cfg));
    }

    @Test
    @DisplayName("buildMiniProgramAttachment — 完整配置产出 miniprogram 结构")
    void attachmentIncludesAllFourInnerFields() {
        Map<String, Object> att = service.buildMiniProgramAttachment(cfg);

        assertNotNull(att);
        assertEquals("miniprogram", att.get("msgtype"));

        @SuppressWarnings("unchecked")
        Map<String, Object> inner = (Map<String, Object>) att.get("miniprogram");
        assertNotNull(inner);
        assertEquals("卡片", inner.get("title"));
        assertEquals("wx-test", inner.get("appid"));
        assertEquals("pages/index/index", inner.get("page"));
        assertEquals("MEDIA1", inner.get("pic_media_id"));
    }

    @Test
    @DisplayName("buildMiniProgramAttachment — 缺 appid 返回 null")
    void attachmentNullWhenMissingAppid() {
        cfg.setMpAppid(null);
        assertNull(service.buildMiniProgramAttachment(cfg));
    }

    @Test
    @DisplayName("buildMiniProgramAttachment — 缺 page 返回 null")
    void attachmentNullWhenMissingPage() {
        cfg.setMpPage(null);
        assertNull(service.buildMiniProgramAttachment(cfg));
    }

    @Test
    @DisplayName("buildMiniProgramAttachment — 缺 title 返回 null")
    void attachmentNullWhenMissingTitle() {
        cfg.setMpTitle(null);
        assertNull(service.buildMiniProgramAttachment(cfg));
    }

    @Test
    @DisplayName("buildMiniProgramAttachment — 缺 media id 返回 null")
    void attachmentNullWhenMissingMediaId() {
        cfg.setMpPicMediaId(null);
        assertNull(service.buildMiniProgramAttachment(cfg));
    }

    @Test
    @DisplayName("buildMiniProgramAttachment — 上传时间为空返回 null")
    void attachmentNullWhenUploadedAtNull() {
        cfg.setMpMediaUploadedAt(null);
        assertNull(service.buildMiniProgramAttachment(cfg));
    }

    @Test
    @DisplayName("buildMiniProgramAttachment — 未启用返回 null")
    void attachmentNullWhenDisabled() {
        cfg.setEnabled(false);
        assertNull(service.buildMiniProgramAttachment(cfg));
    }

    @Test
    @DisplayName("buildMiniProgramAttachment — 素材 2.5 天仍有效")
    void attachmentSurvivesAtTwoAndHalfDays() {
        cfg.setMpMediaUploadedAt(LocalDateTime.now().minus(Duration.ofDays(2)).minusHours(12));
        assertNotNull(service.buildMiniProgramAttachment(cfg));
    }

    // ==================== cardIntended / 纯文本稳态 ====================

    @Test
    @DisplayName("cardIntended — 仅填 appid 即视为意图配卡")
    void cardIntendedTrueWhenOnlyAppidSet() {
        RegionWelcomeConfig textOnly = RegionWelcomeConfig.builder()
            .id(10L).regionCity(CITY).regionDistrict(DISTRICT)
            .mpAppid("wx-only").enabled(true).build();
        assertTrue(RegionWelcomeConfigService.cardIntended(textOnly));
    }

    @Test
    @DisplayName("cardIntended — 四个字段齐全为 true")
    void cardIntendedTrueWhenAllSet() {
        assertTrue(RegionWelcomeConfigService.cardIntended(cfg));
    }

    @Test
    @DisplayName("cardIntended — 四个字段全空为 false")
    void cardIntendedFalseWhenAllBlank() {
        RegionWelcomeConfig textOnly = RegionWelcomeConfig.builder()
            .id(11L).regionCity(CITY).regionDistrict(DISTRICT)
            .enabled(true).build();
        assertFalse(RegionWelcomeConfigService.cardIntended(textOnly));
    }

    @Test
    @DisplayName("cardIntended — null 配置为 false")
    void cardIntendedFalseWhenNull() {
        assertFalse(RegionWelcomeConfigService.cardIntended(null));
    }

    @Test
    @DisplayName("buildMiniProgramAttachment — 纯文本覆盖(卡字段全空)仍返回 null")
    void attachmentNullForTextOnlyConfig() {
        RegionWelcomeConfig textOnly = RegionWelcomeConfig.builder()
            .id(12L).regionCity(CITY).regionDistrict(DISTRICT)
            .welcomeText("欢迎光临")
            .enabled(true).build();
        assertNull(service.buildMiniProgramAttachment(textOnly));
    }

    // ==================== cardConfigIncomplete ====================

    @Test
    @DisplayName("cardConfigIncomplete — 启用且卡字段只填部分为 true")
    void cardConfigIncompleteWhenPartial() {
        RegionWelcomeConfig partial = RegionWelcomeConfig.builder()
            .id(13L).regionCity(CITY).regionDistrict(DISTRICT)
            .mpAppid("wx1234567890abcdef").enabled(true).build();
        assertTrue(service.cardConfigIncomplete(partial));
    }

    @Test
    @DisplayName("cardConfigIncomplete — 启用、三项齐全但无封面为 true")
    void cardConfigIncompleteWhenNoCover() {
        RegionWelcomeConfig noCover = RegionWelcomeConfig.builder()
            .id(14L).regionCity(CITY).regionDistrict(DISTRICT)
            .mpAppid("wx1234567890abcdef").mpPage("pages/x").mpTitle("卡片")
            .enabled(true).build();
        assertTrue(service.cardConfigIncomplete(noCover));
    }

    @Test
    @DisplayName("cardConfigIncomplete — 完整配置为 false")
    void cardConfigIncompleteFalseForComplete() {
        assertFalse(service.cardConfigIncomplete(cfg));
    }

    @Test
    @DisplayName("cardConfigIncomplete — 纯文字配置为 false")
    void cardConfigIncompleteFalseForTextOnly() {
        RegionWelcomeConfig textOnly = RegionWelcomeConfig.builder()
            .id(15L).regionCity(CITY).regionDistrict(DISTRICT)
            .welcomeText("hi").enabled(true).build();
        assertFalse(service.cardConfigIncomplete(textOnly));
    }

    @Test
    @DisplayName("cardConfigIncomplete — 停用配置不提示")
    void cardConfigIncompleteFalseWhenDisabled() {
        RegionWelcomeConfig partial = RegionWelcomeConfig.builder()
            .id(16L).regionCity(CITY).regionDistrict(DISTRICT)
            .mpAppid("wx1234567890abcdef").enabled(false).build();
        assertFalse(service.cardConfigIncomplete(partial));
    }

    // ==================== mediaStatus ====================

    @Test
    @DisplayName("mediaStatus — 无 media id 为 MISSING")
    void mediaStatusMissingWhenNoMediaId() {
        cfg.setMpPicMediaId(null);
        assertEquals(RegionWelcomeConfigService.MediaStatus.MISSING, service.mediaStatus(cfg));
    }

    @Test
    @DisplayName("mediaStatus — 上传时间为空为 MISSING")
    void mediaStatusMissingWhenUploadedAtNull() {
        cfg.setMpMediaUploadedAt(null);
        assertEquals(RegionWelcomeConfigService.MediaStatus.MISSING, service.mediaStatus(cfg));
    }

    @Test
    @DisplayName("mediaStatus — 1 小时为 VALID")
    void mediaStatusValidAtOneHour() {
        cfg.setMpMediaUploadedAt(LocalDateTime.now().minusHours(1));
        assertEquals(RegionWelcomeConfigService.MediaStatus.VALID, service.mediaStatus(cfg));
    }

    @Test
    @DisplayName("mediaStatus — 2 天整为 EXPIRING")
    void mediaStatusExpiringAtTwoDays() {
        cfg.setMpMediaUploadedAt(LocalDateTime.now().minus(Duration.ofDays(2)));
        assertEquals(RegionWelcomeConfigService.MediaStatus.EXPIRING, service.mediaStatus(cfg));
    }

    @Test
    @DisplayName("mediaStatus — 略小于 3 天(过期边界)仍为 EXPIRING")
    void mediaStatusJustUnderThreeDaysIsExpiring() {
        // 用略小于 3 天(3d − 5min)规避真实时钟漂移：边界为包含(≤3 天)。
        cfg.setMpMediaUploadedAt(LocalDateTime.now().minus(Duration.ofDays(3)).plusMinutes(5));
        assertEquals(RegionWelcomeConfigService.MediaStatus.EXPIRING, service.mediaStatus(cfg));
    }

    @Test
    @DisplayName("mediaStatus — 3 天 + 1 小时为 EXPIRED")
    void mediaStatusExpiredAtThreeDaysPlusHour() {
        cfg.setMpMediaUploadedAt(LocalDateTime.now().minusDays(3).minusHours(1));
        assertEquals(RegionWelcomeConfigService.MediaStatus.EXPIRED, service.mediaStatus(cfg));
    }

    // ==================== warmExpiredMedia ====================

    @Test
    void warmReuploadsOnlyEnabledRowsOlderThanTwoDays() {
        when(repo.findByEnabledTrue()).thenReturn(List.of(staleCfg, freshCfg));
        when(storage.readBytesByKey(anyString())).thenReturn("img".getBytes());
        when(wecomApi.uploadMediaImage(any(), any())).thenReturn("M2");
        assertEquals(0, service.warmExpiredMedia());
        verify(wecomApi, times(1)).uploadMediaImage(any(), any());
    }

    @Test
    @DisplayName("warmExpiredMedia — 无封面 key 的行跳过、不读不传")
    void warmSkipsRowWithoutCoverKey() {
        RegionWelcomeConfig noKey = RegionWelcomeConfig.builder()
            .id(9L).regionCity("广州市").regionDistrict("天河区")
            .mpMediaUploadedAt(LocalDateTime.now().minusDays(4))
            .enabled(true).build();
        when(repo.findByEnabledTrue()).thenReturn(List.of(noKey));

        assertEquals(0, service.warmExpiredMedia());

        verify(storage, never()).readBytesByKey(anyString());
        verify(wecomApi, never()).uploadMediaImage(any(), any());
    }

    @Test
    @DisplayName("warmExpiredMedia — 纯文字配置(残留封面)不保温")
    void warmSkipsTextOnlyWithLeftoverCover() {
        RegionWelcomeConfig textOnly = RegionWelcomeConfig.builder()
            .id(21L).regionCity(CITY).regionDistrict(DISTRICT)
            .welcomeText("hi").mpCoverKey("mp-covers/old.jpg")
            .mpMediaUploadedAt(LocalDateTime.now().minusDays(4))
            .enabled(true).build();
        when(repo.findByEnabledTrue()).thenReturn(List.of(textOnly));

        assertEquals(0, service.warmExpiredMedia());

        verify(storage, never()).readBytesByKey(anyString());
        verify(wecomApi, never()).uploadMediaImage(any(), any());
    }

    @Test
    void warmMissingBytesCountsAsFailure() {
        when(repo.findByEnabledTrue()).thenReturn(List.of(staleCfg));
        when(storage.readBytesByKey(anyString())).thenReturn(null);
        assertEquals(1, service.warmExpiredMedia());
    }

    // ==================== 视频附件 / 状态 / 保温 ====================

    @Test
    @DisplayName("buildVideoAttachment — 完整且新鲜产出 video 结构")
    void buildVideoAttachmentValid() {
        RegionWelcomeConfig c = RegionWelcomeConfig.builder()
            .id(1L).regionCity(CITY).regionDistrict(DISTRICT).enabled(true)
            .videoMediaId("VMEDIA").videoMediaUploadedAt(LocalDateTime.now().minusHours(1)).build();
        Map<String, Object> att = service.buildVideoAttachment(c);
        assertNotNull(att);
        assertEquals("video", att.get("msgtype"));
        @SuppressWarnings("unchecked")
        Map<String, Object> inner = (Map<String, Object>) att.get("video");
        assertEquals("VMEDIA", inner.get("media_id"));
    }

    @Test
    @DisplayName("buildVideoAttachment — 停用/缺 media/过期 返回 null")
    void buildVideoAttachmentUnavailable() {
        assertNull(service.buildVideoAttachment(RegionWelcomeConfig.builder()
            .id(1L).regionCity(CITY).regionDistrict(DISTRICT).enabled(false)
            .videoMediaId("V").videoMediaUploadedAt(LocalDateTime.now()).build()));
        assertNull(service.buildVideoAttachment(RegionWelcomeConfig.builder()
            .id(1L).regionCity(CITY).regionDistrict(DISTRICT).enabled(true)
            .videoMediaUploadedAt(LocalDateTime.now()).build()));
        assertNull(service.buildVideoAttachment(RegionWelcomeConfig.builder()
            .id(1L).regionCity(CITY).regionDistrict(DISTRICT).enabled(true)
            .videoMediaId("V").videoMediaUploadedAt(LocalDateTime.now().minusDays(4)).build()));
    }

    @Test
    @DisplayName("videoMediaStatus — 无 media/新鲜/临界/过期")
    void videoMediaStatusStates() {
        RegionWelcomeConfig c = RegionWelcomeConfig.builder()
            .id(1L).regionCity(CITY).regionDistrict(DISTRICT).enabled(true).build();
        assertEquals(RegionWelcomeConfigService.MediaStatus.MISSING, service.videoMediaStatus(c));
        c.setVideoMediaId("V");
        c.setVideoMediaUploadedAt(LocalDateTime.now().minusHours(1));
        assertEquals(RegionWelcomeConfigService.MediaStatus.VALID, service.videoMediaStatus(c));
        c.setVideoMediaUploadedAt(LocalDateTime.now().minus(Duration.ofDays(2)));
        assertEquals(RegionWelcomeConfigService.MediaStatus.EXPIRING, service.videoMediaStatus(c));
        c.setVideoMediaUploadedAt(LocalDateTime.now().minusDays(3).minusHours(1));
        assertEquals(RegionWelcomeConfigService.MediaStatus.EXPIRED, service.videoMediaStatus(c));
    }

    @Test
    @DisplayName("warmExpiredMedia — 过期视频重传")
    void warmReuploadsStaleVideo() {
        RegionWelcomeConfig v = RegionWelcomeConfig.builder()
            .id(5L).regionCity(CITY).regionDistrict(DISTRICT).enabled(true)
            .videoKey("welcome-videos/v.mp4")
            .videoMediaUploadedAt(LocalDateTime.now().minusDays(3)).build();
        when(repo.findByEnabledTrue()).thenReturn(List.of(v));
        when(storage.readBytesByKey("welcome-videos/v.mp4")).thenReturn("vid".getBytes());
        when(wecomApi.uploadMediaVideo(any(), any())).thenReturn("NEWV");

        assertEquals(0, service.warmExpiredMedia());
        verify(wecomApi).uploadMediaVideo(any(), any());
    }
}
