package com.bookstore.qrcode.service;

import com.bookstore.qrcode.entity.RegionWelcomeConfig;
import com.bookstore.qrcode.repository.RegionWelcomeConfigRepository;
import com.bookstore.qrcode.wecom.WecomApiClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.multipart.MultipartFile;

import java.time.LocalDateTime;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * RegionWelcomeConfigService 保存 / 校验 / 素材预上传测试。
 *
 * @author Bookstore Dev
 * @since 2026-12-01
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("RegionWelcomeConfigService 保存与校验")
class RegionWelcomeConfigServiceSaveTest {

    private static final String CITY = "佛山市";
    private static final String DISTRICT = "禅城区";
    private static final String APPID = "wx1234567890abcdef";

    @Mock private RegionWelcomeConfigRepository repo;
    @Mock private FileStorageService storage;
    @Mock private WecomApiClient wecomApi;

    @InjectMocks private RegionWelcomeConfigService service;

    @BeforeEach
    void setUp() {
        // 避免 save 返回 null；lenient 以兼容仅校验、不落库的用例
        lenient().when(repo.save(any(RegionWelcomeConfig.class)))
            .thenAnswer(inv -> inv.getArgument(0));
    }

    // ==================== 辅助 ====================

    private static MultipartFile jpgCover(String filename) {
        return new MockMultipartFile("cover", filename, "image/jpeg", "img".getBytes());
    }

    private static RegionWelcomeConfigService.ConfigForm form() {
        return new RegionWelcomeConfigService.ConfigForm(
            CITY, DISTRICT, "您好", null, null, null, null, null, null, null);
    }

    private static RegionWelcomeConfigService.ConfigForm form(String title) {
        return new RegionWelcomeConfigService.ConfigForm(
            CITY, DISTRICT, "您好", null, null, title, null, null, null, null);
    }

    private static RegionWelcomeConfigService.ConfigForm formWithCover(String title, MultipartFile cover) {
        return new RegionWelcomeConfigService.ConfigForm(
            CITY, DISTRICT, "您好", APPID, "pages/x", title, null, cover, null, null);
    }

    // ==================== 校验 ====================

    @Test
    @DisplayName("create — trim 城市/区县/文本且 enabled 默认 true")
    void createTrimsFieldsAndDefaultsEnabledTrue() {
        when(storage.storeWithKey(any(), eq("mp-covers")))
            .thenReturn(new FileStorageService.StoredImage("http://x/c.jpg", "mp-covers/c.jpg"));
        when(storage.readBytesByKey("mp-covers/c.jpg")).thenReturn("img".getBytes());
        when(wecomApi.uploadMediaImage(any(), any())).thenReturn("M");
        var form = new RegionWelcomeConfigService.ConfigForm(
            " 佛山市 ", " 禅城区 ", " 你好 ",
            " " + APPID + " ", " pages/x ", " 卡片 ", null, jpgCover("c.jpg"), null, null);

        var result = service.create(form);

        assertEquals("佛山市", result.config().getRegionCity());
        assertEquals("禅城区", result.config().getRegionDistrict());
        assertEquals("你好", result.config().getWelcomeText());
        assertEquals(APPID, result.config().getMpAppid());
        assertEquals("pages/x", result.config().getMpPage());
        assertEquals("卡片", result.config().getMpTitle());
        assertTrue(result.config().getEnabled());
        assertFalse(result.mediaUploadFailed());
        verify(repo).existsByRegionCityAndRegionDistrictAndSchoolId("佛山市", "禅城区", "");
    }

    @Test
    @DisplayName("create — 卡字段只填部分时拒绝")
    void partialMiniProgramFieldsRejected() {
        var form = new RegionWelcomeConfigService.ConfigForm(
            CITY, DISTRICT, "您好", APPID, null, "卡片", null, jpgCover("a.jpg"), null, null);

        var ex = assertThrows(IllegalArgumentException.class, () -> service.create(form));

        assertTrue(ex.getMessage().contains("同时填写"));
        verify(repo, never()).save(any());
        verify(storage, never()).storeWithKey(any(), any());
    }

    @Test
    @DisplayName("create — 卡字段齐全但无封面时拒绝")
    void cardFieldsWithoutCoverRejected() {
        var form = new RegionWelcomeConfigService.ConfigForm(
            CITY, DISTRICT, "您好", APPID, "pages/x", "卡片", null, null, null, null);

        var ex = assertThrows(IllegalArgumentException.class, () -> service.create(form));

        assertTrue(ex.getMessage().contains("封面"));
        verify(repo, never()).save(any());
    }

    @Test
    @DisplayName("create — 纯文字配置(卡字段全空)允许，不要求封面")
    void textOnlyConfigAllowed() {
        var result = service.create(form());

        assertNull(result.config().getMpAppid());
        assertNull(result.config().getMpPage());
        assertNull(result.config().getMpTitle());
        verify(repo).save(any());
        verify(storage, never()).storeWithKey(any(), any());
    }

    @Test
    @DisplayName("create — 重复区县拒绝")
    void createRejectsDuplicateDistrict() {
        when(repo.existsByRegionCityAndRegionDistrictAndSchoolId(CITY, DISTRICT, "")).thenReturn(true);

        var ex = assertThrows(IllegalArgumentException.class, () -> service.create(form()));

        assertTrue(ex.getMessage().contains("已存在"));
        verify(repo, never()).save(any());
    }

    @Test
    @DisplayName("create — 学校行按 schoolId 判重")
    void createRejectsDuplicateSchool() {
        when(repo.existsBySchoolId("SCH-A")).thenReturn(true);
        var form = new RegionWelcomeConfigService.ConfigForm(
            CITY, DISTRICT, "您好", null, null, null, null, null, "SCH-A", "A校");
        assertTrue(assertThrows(IllegalArgumentException.class, () -> service.create(form))
            .getMessage().contains("该学校已存在"));
        verify(repo, never()).save(any());
    }

    @Test
    @DisplayName("create — schoolId 空串归一，落库为区县通用行")
    void createNormalizesBlankSchoolIdToEmpty() {
        var form = new RegionWelcomeConfigService.ConfigForm(
            CITY, DISTRICT, "您好", null, null, null, null, null, "   ", null);
        var result = service.create(form);
        assertEquals("", result.config().getSchoolId());
        verify(repo).existsByRegionCityAndRegionDistrictAndSchoolId(CITY, DISTRICT, "");
    }

    @Test
    @DisplayName("create — 欢迎语 501 字拒绝")
    void welcomeTextOver500IsRejected() {
        var form = new RegionWelcomeConfigService.ConfigForm(
            CITY, DISTRICT, "欢".repeat(501), null, null, "卡片", null, null, null, null);

        var ex = assertThrows(IllegalArgumentException.class, () -> service.create(form));

        assertTrue(ex.getMessage().contains("500"));
        verify(repo, never()).save(any());
    }

    @Test
    @DisplayName("create — 22 个汉字(66 字节)标题拒绝")
    void titleOver64Utf8BytesIsRejected() {
        String title22Chinese = "一二三四五六七八九十一二三四五六七八九十一二"; // 22 字 = 66 字节

        var ex = assertThrows(IllegalArgumentException.class, () -> service.create(form(title22Chinese)));

        assertTrue(ex.getMessage().contains("64"));
        verify(repo, never()).save(any());
    }

    @Test
    @DisplayName("create — 封面错误扩展名拒绝")
    void badCoverExtensionIsRejected() {
        MultipartFile cover = new MockMultipartFile("cover", "a.txt", "text/plain", "img".getBytes());

        assertThrows(IllegalArgumentException.class, () -> service.create(formWithCover("卡片", cover)));

        verify(storage, never()).storeWithKey(any(), any());
        verify(repo, never()).save(any());
    }

    @Test
    @DisplayName("create — 封面超过 10MB 拒绝")
    void coverOver10MbIsRejected() {
        byte[] big = new byte[(int) RegionWelcomeConfigService.COVER_MAX_BYTES + 1];
        MultipartFile cover = new MockMultipartFile("cover", "big.jpg", "image/jpeg", big);

        assertThrows(IllegalArgumentException.class, () -> service.create(formWithCover("卡片", cover)));

        verify(storage, never()).storeWithKey(any(), any());
        verify(repo, never()).save(any());
    }

    @Test
    @DisplayName("create — 存储失败包装为 IllegalArgumentException 且不落库")
    void storeFailureWrappedAndNothingSaved() {
        when(storage.storeWithKey(any(), eq("mp-covers")))
            .thenThrow(new RuntimeException("disk full"));

        var ex = assertThrows(IllegalArgumentException.class,
            () -> service.create(formWithCover("卡片", jpgCover("a.jpg"))));

        assertTrue(ex.getMessage().contains("封面保存失败"));
        verify(repo, never()).save(any());
    }

    @Test
    @DisplayName("create — 素材上传失败保留配置并清空 media")
    void mediaUploadFailureKeepsConfigAndClearsMedia() {
        when(storage.storeWithKey(any(), eq("mp-covers")))
            .thenReturn(new FileStorageService.StoredImage("http://x/c.jpg", "mp-covers/c.jpg"));
        when(storage.readBytesByKey("mp-covers/c.jpg")).thenReturn("img".getBytes());
        when(wecomApi.uploadMediaImage(any(), any())).thenThrow(new RuntimeException("boom"));

        var result = service.create(formWithCover("标题", jpgCover("c.jpg")));

        assertTrue(result.mediaUploadFailed());
        assertNull(result.config().getMpPicMediaId());
        assertNotNull(result.config().getMpCoverKey());
        verify(repo, atLeastOnce()).save(any());
    }

    @Test
    @DisplayName("create — AppID 格式不合法时拒绝")
    void invalidAppIdFormatRejected() {
        var form = new RegionWelcomeConfigService.ConfigForm(
            CITY, DISTRICT, "您好", "wx-app", "pages/x", "卡片", null, null, null, null);

        var ex = assertThrows(IllegalArgumentException.class, () -> service.create(form));

        assertTrue(ex.getMessage().contains("AppID"));
        verify(repo, never()).save(any());
    }

    @Test
    @DisplayName("create — 停用配置允许卡字段不完整")
    void createDisabledAllowsPartialMiniProgramFields() {
        var form = new RegionWelcomeConfigService.ConfigForm(
            CITY, DISTRICT, "您好", APPID, null, "卡片", false, null, null, null);

        var result = service.create(form);

        assertFalse(result.config().getEnabled());
        verify(repo).save(any());
    }

    // ==================== 编辑 ====================

    @Test
    @DisplayName("update — 启用状态卡字段只填部分时拒绝")
    void updatePartialMiniProgramFieldsRejected() {
        RegionWelcomeConfig cfg = RegionWelcomeConfig.builder()
            .id(1L).regionCity(CITY).regionDistrict(DISTRICT).enabled(true).build();
        when(repo.findById(1L)).thenReturn(Optional.of(cfg));
        var form = new RegionWelcomeConfigService.ConfigForm(
            CITY, DISTRICT, "您好", APPID, null, "卡片", true, jpgCover("a.jpg"), null, null);

        var ex = assertThrows(IllegalArgumentException.class, () -> service.update(1L, form));

        assertTrue(ex.getMessage().contains("同时填写"));
        verify(repo, never()).save(any());
    }

    @Test
    @DisplayName("update — 启用且无可用封面时拒绝配卡")
    void updateCardWithoutAnyCoverRejected() {
        RegionWelcomeConfig cfg = RegionWelcomeConfig.builder()
            .id(1L).regionCity(CITY).regionDistrict(DISTRICT).enabled(true).build();
        when(repo.findById(1L)).thenReturn(Optional.of(cfg));
        var form = new RegionWelcomeConfigService.ConfigForm(
            CITY, DISTRICT, "您好", APPID, "pages/x", "卡片", true, null, null, null);

        var ex = assertThrows(IllegalArgumentException.class, () -> service.update(1L, form));

        assertTrue(ex.getMessage().contains("封面"));
        verify(repo, never()).save(any());
    }

    @Test
    @DisplayName("update — 停用配置允许卡字段不完整")
    void updateDisabledAllowsPartialMiniProgramFields() {
        RegionWelcomeConfig cfg = RegionWelcomeConfig.builder()
            .id(1L).regionCity(CITY).regionDistrict(DISTRICT).enabled(true)
            .mpCoverKey("mp-covers/old.jpg").build();
        when(repo.findById(1L)).thenReturn(Optional.of(cfg));
        var form = new RegionWelcomeConfigService.ConfigForm(
            CITY, DISTRICT, "您好", APPID, null, "卡片", false, null, null, null);

        var result = service.update(1L, form);

        assertFalse(result.config().getEnabled());
        verify(repo).save(any());
    }

    @Test
    @DisplayName("update — 未换封面不重传素材且保留原封面/media")
    void updateWithoutNewCoverDoesNotUploadMedia() {
        RegionWelcomeConfig cfg = RegionWelcomeConfig.builder()
            .id(1L).regionCity(CITY).regionDistrict(DISTRICT)
            .welcomeText("旧").mpTitle("旧标题")
            .mpCoverUrl("http://x/old.jpg").mpCoverKey("mp-covers/old.jpg")
            .mpPicMediaId("OLD_MEDIA").mpMediaUploadedAt(LocalDateTime.now().minusHours(1))
            .enabled(true).build();
        when(repo.findById(1L)).thenReturn(Optional.of(cfg));

        var form = new RegionWelcomeConfigService.ConfigForm(
            CITY, DISTRICT, "新文案", APPID, "pages/x", "新标题", true, null, null, null);
        var result = service.update(1L, form);

        assertFalse(result.mediaUploadFailed());
        verify(wecomApi, never()).uploadMediaImage(any(), any());
        assertEquals("mp-covers/old.jpg", result.config().getMpCoverKey());
        assertEquals("OLD_MEDIA", result.config().getMpPicMediaId());
        assertEquals("新文案", result.config().getWelcomeText());
    }

    @Test
    @DisplayName("update — 换封面后删除旧 key 并重传素材")
    void updateWithNewCoverDeletesOldKey() {
        RegionWelcomeConfig cfg = RegionWelcomeConfig.builder()
            .id(1L).regionCity(CITY).regionDistrict(DISTRICT)
            .mpCoverUrl("http://x/old.jpg").mpCoverKey("mp-covers/old.jpg")
            .enabled(true).build();
        when(repo.findById(1L)).thenReturn(Optional.of(cfg));
        when(storage.storeWithKey(any(), eq("mp-covers")))
            .thenReturn(new FileStorageService.StoredImage("http://x/new.jpg", "mp-covers/new.jpg"));
        when(storage.readBytesByKey("mp-covers/new.jpg")).thenReturn("img".getBytes());
        when(wecomApi.uploadMediaImage(any(), any())).thenReturn("NEW_MEDIA");

        var result = service.update(1L, formWithCover("卡片", jpgCover("new.jpg")));

        verify(storage).deleteByKey("mp-covers/old.jpg");
        assertEquals("mp-covers/new.jpg", result.config().getMpCoverKey());
        assertEquals("NEW_MEDIA", result.config().getMpPicMediaId());
        assertFalse(result.mediaUploadFailed());
    }

    @Test
    @DisplayName("create — DataIntegrityViolationException 转为「该区县已存在配置」")
    void dataIntegrityViolationBecomesDuplicateMessage() {
        when(repo.save(any(RegionWelcomeConfig.class)))
            .thenThrow(new DataIntegrityViolationException("dup"));

        var ex = assertThrows(IllegalArgumentException.class, () -> service.create(form()));

        assertEquals("该区县已存在配置", ex.getMessage());
    }

    // ==================== 其它 ====================

    @Test
    @DisplayName("get — 不存在抛「配置不存在」")
    void getMissingThrows() {
        when(repo.findById(9L)).thenReturn(Optional.empty());

        var ex = assertThrows(IllegalArgumentException.class, () -> service.get(9L));

        assertEquals("配置不存在", ex.getMessage());
    }

    @Test
    @DisplayName("delete — 删除封面 key 并删记录")
    void deleteRemovesCoverKeyAndRow() {
        RegionWelcomeConfig cfg = RegionWelcomeConfig.builder()
            .id(2L).regionCity(CITY).regionDistrict(DISTRICT)
            .mpCoverKey("mp-covers/x.jpg").enabled(true).build();
        when(repo.findById(2L)).thenReturn(Optional.of(cfg));

        service.delete(2L);

        verify(storage).deleteByKey("mp-covers/x.jpg");
        verify(repo).delete(cfg);
    }

    @Test
    @DisplayName("reuploadCover — 无封面 key 返回 false")
    void reuploadCoverWithoutKeyReturnsFalse() {
        RegionWelcomeConfig cfg = RegionWelcomeConfig.builder()
            .id(3L).regionCity(CITY).regionDistrict(DISTRICT).enabled(true).build();
        when(repo.findById(3L)).thenReturn(Optional.of(cfg));

        assertFalse(service.reuploadCover(3L));
        verify(wecomApi, never()).uploadMediaImage(any(), any());
    }
}
