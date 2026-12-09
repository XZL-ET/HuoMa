package com.bookstore.qrcode.service;

import com.bookstore.qrcode.entity.RegionWelcomeConfig;
import com.bookstore.qrcode.entity.RegionWelcomeConfigSchool;
import com.bookstore.qrcode.repository.RegionWelcomeConfigRepository;
import com.bookstore.qrcode.repository.RegionWelcomeConfigSchoolRepository;
import com.bookstore.qrcode.wecom.WecomApiClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.multipart.MultipartFile;

import java.time.LocalDateTime;
import java.util.List;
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
    @Mock private RegionWelcomeConfigSchoolRepository linkRepo;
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

    private static MultipartFile mp4(String name) {
        return new MockMultipartFile("video", name, "video/mp4", "vid".getBytes());
    }

    private static RegionWelcomeConfigService.SchoolRef school(String id, String name) {
        return new RegionWelcomeConfigService.SchoolRef(id, name);
    }

    private static RegionWelcomeConfigService.ConfigForm form() {
        return new RegionWelcomeConfigService.ConfigForm(
            CITY, DISTRICT, "您好", null, null, null, null, null, null, List.of());
    }

    private static RegionWelcomeConfigService.ConfigForm form(String title) {
        return new RegionWelcomeConfigService.ConfigForm(
            CITY, DISTRICT, "您好", null, null, title, null, null, null, List.of());
    }

    private static RegionWelcomeConfigService.ConfigForm formWithCover(String title, MultipartFile cover) {
        return new RegionWelcomeConfigService.ConfigForm(
            CITY, DISTRICT, "您好", APPID, "pages/x", title, null, cover, null, List.of());
    }

    private static RegionWelcomeConfigService.ConfigForm formWithSchools(
            List<RegionWelcomeConfigService.SchoolRef> schools) {
        return new RegionWelcomeConfigService.ConfigForm(
            CITY, DISTRICT, "您好", null, null, null, null, null, null, schools);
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
            " " + APPID + " ", " pages/x ", " 卡片 ", null, jpgCover("c.jpg"), null, List.of());

        var result = service.create(form);

        assertEquals("佛山市", result.config().getRegionCity());
        assertEquals("禅城区", result.config().getRegionDistrict());
        assertEquals("你好", result.config().getWelcomeText());
        assertEquals(APPID, result.config().getMpAppid());
        assertEquals("pages/x", result.config().getMpPage());
        assertEquals("卡片", result.config().getMpTitle());
        assertTrue(result.config().getEnabled());
        assertFalse(result.mediaUploadFailed());
        verify(repo).countDistrictGeneric("佛山市", "禅城区", null);
    }

    @Test
    @DisplayName("create — 卡字段只填部分时拒绝")
    void partialMiniProgramFieldsRejected() {
        var form = new RegionWelcomeConfigService.ConfigForm(
            CITY, DISTRICT, "您好", APPID, null, "卡片", null, jpgCover("a.jpg"), null, List.of());

        var ex = assertThrows(IllegalArgumentException.class, () -> service.create(form));

        assertTrue(ex.getMessage().contains("同时填写"));
        verify(repo, never()).save(any());
        verify(storage, never()).storeWithKey(any(), any());
    }

    @Test
    @DisplayName("create — 卡字段齐全但无封面时拒绝")
    void cardFieldsWithoutCoverRejected() {
        var form = new RegionWelcomeConfigService.ConfigForm(
            CITY, DISTRICT, "您好", APPID, "pages/x", "卡片", null, null, null, List.of());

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
    @DisplayName("create — 重复区县通用配置拒绝")
    void createRejectsDuplicateDistrict() {
        when(repo.countDistrictGeneric(CITY, DISTRICT, null)).thenReturn(1L);

        var ex = assertThrows(IllegalArgumentException.class, () -> service.create(form()));

        assertTrue(ex.getMessage().contains("已存在"));
        verify(repo, never()).save(any());
    }

    @Test
    @DisplayName("create — 学校已被其它配置占用时拒绝")
    void createRejectsDuplicateSchool() {
        when(linkRepo.existsBySchoolId("SCH-A")).thenReturn(true);
        var form = formWithSchools(List.of(school("SCH-A", "A校")));

        assertTrue(assertThrows(IllegalArgumentException.class, () -> service.create(form))
            .getMessage().contains("该学校已存在"));
        verify(repo, never()).save(any());
    }

    @Test
    @DisplayName("create — schoolId 空白的学校项被丢弃，落库为区县通用")
    void createDropsBlankSchoolIds() {
        var result = service.create(formWithSchools(List.of(school("   ", ""))));

        assertNotNull(result.config());
        verify(repo).countDistrictGeneric(CITY, DISTRICT, null);
        verify(linkRepo, never()).saveAll(any());
    }

    @Test
    @DisplayName("create — 一条配置挂多校，逐行写入子表")
    void createWritesMultipleSchoolLinks() {
        var result = service.create(formWithSchools(List.of(
            school("SCH-A", "A校"), school("SCH-B", "B校"))));

        assertNotNull(result.config());
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<RegionWelcomeConfigSchool>> captor =
            ArgumentCaptor.forClass(List.class);
        verify(linkRepo).saveAll(captor.capture());
        assertEquals(2, captor.getValue().size());
        assertEquals(List.of("SCH-A", "SCH-B"),
            captor.getValue().stream().map(RegionWelcomeConfigSchool::getSchoolId).toList());
        verify(repo, never()).countDistrictGeneric(any(), any(), any());
    }

    @Test
    @DisplayName("create — 同一学校重复勾选去重")
    void createDeduplicatesSameSchool() {
        service.create(formWithSchools(List.of(
            school("SCH-A", "A校"), school("SCH-A", "A校（重复）"))));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<RegionWelcomeConfigSchool>> captor =
            ArgumentCaptor.forClass(List.class);
        verify(linkRepo).saveAll(captor.capture());
        assertEquals(1, captor.getValue().size());
    }

    @Test
    @DisplayName("create — 欢迎语 501 字拒绝")
    void welcomeTextOver500IsRejected() {
        var form = new RegionWelcomeConfigService.ConfigForm(
            CITY, DISTRICT, "欢".repeat(501), null, null, "卡片", null, null, null, List.of());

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
            CITY, DISTRICT, "您好", "wx-app", "pages/x", "卡片", null, null, null, List.of());

        var ex = assertThrows(IllegalArgumentException.class, () -> service.create(form));

        assertTrue(ex.getMessage().contains("AppID"));
        verify(repo, never()).save(any());
    }

    @Test
    @DisplayName("create — 停用配置允许卡字段不完整")
    void createDisabledAllowsPartialMiniProgramFields() {
        var form = new RegionWelcomeConfigService.ConfigForm(
            CITY, DISTRICT, "您好", APPID, null, "卡片", false, null, null, List.of());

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
            CITY, DISTRICT, "您好", APPID, null, "卡片", true, jpgCover("a.jpg"), null, List.of());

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
            CITY, DISTRICT, "您好", APPID, "pages/x", "卡片", true, null, null, List.of());

        var ex = assertThrows(IllegalArgumentException.class, () -> service.update(1L, form));

        assertTrue(ex.getMessage().contains("封面"));
        verify(repo, never()).save(any());
    }

    @Test
    @DisplayName("update — 学校被其它配置占用时拒绝（排除自身）")
    void updateRejectsSchoolClaimedByAnotherConfig() {
        RegionWelcomeConfig cfg = RegionWelcomeConfig.builder()
            .id(1L).regionCity(CITY).regionDistrict(DISTRICT).enabled(true).build();
        when(repo.findById(1L)).thenReturn(Optional.of(cfg));
        when(linkRepo.existsBySchoolIdAndConfigIdNot("SCH-A", 1L)).thenReturn(true);
        var form = formWithSchools(List.of(school("SCH-A", "A校")));

        assertTrue(assertThrows(IllegalArgumentException.class, () -> service.update(1L, form))
            .getMessage().contains("该学校已存在"));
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
            CITY, DISTRICT, "您好", APPID, null, "卡片", false, null, null, List.of());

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
            CITY, DISTRICT, "新文案", APPID, "pages/x", "新标题", true, null, null, List.of());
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
    @DisplayName("update — 替换学校行先清后写")
    void updateReplacesSchoolLinks() {
        RegionWelcomeConfig cfg = RegionWelcomeConfig.builder()
            .id(7L).regionCity(CITY).regionDistrict(DISTRICT).enabled(true).build();
        when(repo.findById(7L)).thenReturn(Optional.of(cfg));

        service.update(7L, formWithSchools(List.of(school("SCH-B", "B校"))));

        verify(linkRepo).deleteByConfigId(7L);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<RegionWelcomeConfigSchool>> captor =
            ArgumentCaptor.forClass(List.class);
        verify(linkRepo).saveAll(captor.capture());
        assertEquals("SCH-B", captor.getValue().get(0).getSchoolId());
        assertEquals(7L, captor.getValue().get(0).getConfigId());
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
    @DisplayName("delete — 删子表行、封面 key 与记录")
    void deleteRemovesCoverKeyAndRow() {
        RegionWelcomeConfig cfg = RegionWelcomeConfig.builder()
            .id(2L).regionCity(CITY).regionDistrict(DISTRICT)
            .mpCoverKey("mp-covers/x.jpg").enabled(true).build();
        when(repo.findById(2L)).thenReturn(Optional.of(cfg));

        service.delete(2L);

        verify(linkRepo).deleteByConfigId(2L);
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

    // ==================== 视频 ====================

    @Test
    @DisplayName("create — 非 mp4 视频拒绝")
    void createRejectsNonMp4Video() {
        var form = new RegionWelcomeConfigService.ConfigForm(
            CITY, DISTRICT, "您好", null, null, null, true, null,
            new MockMultipartFile("video", "a.avi", "video/x-msvideo", "v".getBytes()), List.of());
        var ex = assertThrows(IllegalArgumentException.class, () -> service.create(form));
        assertTrue(ex.getMessage().contains("mp4"));
        verify(storage, never()).storeVideo(any(), any());
    }

    @Test
    @DisplayName("create — 视频超过 10MB 拒绝")
    void createRejectsOversizeVideo() {
        byte[] big = new byte[(int) RegionWelcomeConfigService.VIDEO_MAX_BYTES + 1];
        var form = new RegionWelcomeConfigService.ConfigForm(
            CITY, DISTRICT, "您好", null, null, null, true, null,
            new MockMultipartFile("video", "big.mp4", "video/mp4", big), List.of());
        var ex = assertThrows(IllegalArgumentException.class, () -> service.create(form));
        assertTrue(ex.getMessage().contains("10MB"));
        verify(storage, never()).storeVideo(any(), any());
    }

    @Test
    @DisplayName("create — 视频存 OSS 并上传临时素材")
    void createStoresAndUploadsVideo() {
        when(storage.storeVideo(any(), eq("welcome-videos")))
            .thenReturn(new FileStorageService.StoredFile("http://x/v.mp4", "welcome-videos/v.mp4"));
        when(storage.readBytesByKey("welcome-videos/v.mp4")).thenReturn("vid".getBytes());
        when(wecomApi.uploadMediaVideo(any(), any())).thenReturn("VMEDIA");

        var result = service.create(new RegionWelcomeConfigService.ConfigForm(
            CITY, DISTRICT, "您好", null, null, null, true, null, mp4("intro.mp4"), List.of()));

        assertEquals("welcome-videos/v.mp4", result.config().getVideoKey());
        assertEquals("VMEDIA", result.config().getVideoMediaId());
        assertFalse(result.videoUploadFailed());
    }

    @Test
    @DisplayName("create — 视频上传失败清 media 但保留 key")
    void createVideoUploadFailureKeepsKey() {
        when(storage.storeVideo(any(), any()))
            .thenReturn(new FileStorageService.StoredFile("http://x/v.mp4", "welcome-videos/v.mp4"));
        when(storage.readBytesByKey(any())).thenReturn("vid".getBytes());
        when(wecomApi.uploadMediaVideo(any(), any())).thenThrow(new RuntimeException("boom"));

        var result = service.create(new RegionWelcomeConfigService.ConfigForm(
            CITY, DISTRICT, "您好", null, null, null, true, null, mp4("intro.mp4"), List.of()));

        assertTrue(result.videoUploadFailed());
        assertNull(result.config().getVideoMediaId());
        assertEquals("welcome-videos/v.mp4", result.config().getVideoKey());
    }

    @Test
    @DisplayName("update — 未重选视频保留原 key 与 media，不重传")
    void updateWithoutNewVideoKeepsExisting() {
        RegionWelcomeConfig cfg = RegionWelcomeConfig.builder()
            .id(1L).regionCity(CITY).regionDistrict(DISTRICT)
            .videoKey("welcome-videos/old.mp4").videoMediaId("OLD")
            .videoMediaUploadedAt(LocalDateTime.now().minusHours(1)).enabled(true).build();
        when(repo.findById(1L)).thenReturn(Optional.of(cfg));

        var result = service.update(1L, new RegionWelcomeConfigService.ConfigForm(
            CITY, DISTRICT, "新文案", null, null, null, true, null, null, List.of()));

        verify(storage, never()).storeVideo(any(), any());
        verify(wecomApi, never()).uploadMediaVideo(any(), any());
        assertEquals("welcome-videos/old.mp4", result.config().getVideoKey());
        assertEquals("OLD", result.config().getVideoMediaId());
    }

    @Test
    @DisplayName("update — 换视频删旧 key 并重传")
    void updateReplacesVideoDeletesOldKey() {
        RegionWelcomeConfig cfg = RegionWelcomeConfig.builder()
            .id(1L).regionCity(CITY).regionDistrict(DISTRICT)
            .videoKey("welcome-videos/old.mp4").enabled(true).build();
        when(repo.findById(1L)).thenReturn(Optional.of(cfg));
        when(storage.storeVideo(any(), eq("welcome-videos")))
            .thenReturn(new FileStorageService.StoredFile("http://x/new.mp4", "welcome-videos/new.mp4"));
        when(storage.readBytesByKey("welcome-videos/new.mp4")).thenReturn("vid".getBytes());
        when(wecomApi.uploadMediaVideo(any(), any())).thenReturn("NEW");

        var result = service.update(1L, new RegionWelcomeConfigService.ConfigForm(
            CITY, DISTRICT, "您好", null, null, null, true, null, mp4("new.mp4"), List.of()));

        verify(storage).deleteByKey("welcome-videos/old.mp4");
        assertEquals("NEW", result.config().getVideoMediaId());
    }

    @Test
    @DisplayName("delete — 删除视频 key")
    void deleteRemovesVideoKey() {
        RegionWelcomeConfig cfg = RegionWelcomeConfig.builder()
            .id(2L).regionCity(CITY).regionDistrict(DISTRICT)
            .videoKey("welcome-videos/v.mp4").enabled(true).build();
        when(repo.findById(2L)).thenReturn(Optional.of(cfg));

        service.delete(2L);

        verify(storage).deleteByKey("welcome-videos/v.mp4");
    }

    @Test
    @DisplayName("removeVideo — 清空视频字段并删除 OSS 文件")
    void removeVideoClearsFieldsAndDeletesKey() {
        RegionWelcomeConfig cfg = RegionWelcomeConfig.builder()
            .id(3L).regionCity(CITY).regionDistrict(DISTRICT)
            .videoKey("welcome-videos/v.mp4").videoUrl("http://x/v.mp4")
            .videoMediaId("MID").videoMediaUploadedAt(LocalDateTime.now())
            .enabled(true).build();
        when(repo.findById(3L)).thenReturn(Optional.of(cfg));

        boolean removed = service.removeVideo(3L);

        assertTrue(removed);
        assertNull(cfg.getVideoKey());
        assertNull(cfg.getVideoUrl());
        assertNull(cfg.getVideoMediaId());
        assertNull(cfg.getVideoMediaUploadedAt());
        verify(storage).deleteByKey("welcome-videos/v.mp4");
        verify(repo).save(cfg);
    }

    @Test
    @DisplayName("removeVideo — 无视频返回 false 且不落库不删文件")
    void removeVideoWithoutKeyReturnsFalse() {
        RegionWelcomeConfig cfg = RegionWelcomeConfig.builder()
            .id(4L).regionCity(CITY).regionDistrict(DISTRICT).enabled(true).build();
        when(repo.findById(4L)).thenReturn(Optional.of(cfg));

        assertFalse(service.removeVideo(4L));

        verify(storage, never()).deleteByKey(any());
        verify(repo, never()).save(any());
    }
}
