package com.bookstore.qrcode.service;

import com.bookstore.qrcode.entity.RegionWelcomeConfig;
import com.bookstore.qrcode.entity.RegionWelcomeConfigSchool;
import com.bookstore.qrcode.repository.RegionWelcomeConfigRepository;
import com.bookstore.qrcode.repository.RegionWelcomeConfigSchoolRepository;
import com.bookstore.qrcode.wecom.WecomApiClient;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Collection;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 地区欢迎语与小程序卡配置服务：校验、增删改，以及保存时立即预上传企微图片素材。
 *
 * <p>刻意不在类上加 {@code @Transactional}：封面与字段需要先落库，
 * 即便后续企微素材上传失败，用户仍可通过「重新上传封面」补传，而不会整体回滚。</p>
 *
 * <p>学校作用域用子表 {@link RegionWelcomeConfigSchool} 表达：一条配置可挂多所学校，
 * 不挂任何学校即为「区县通用」。某校至多隶属于一条配置（{@code school_id} 全局唯一）。</p>
 *
 * @author Bookstore Dev
 * @since 2026-12-01
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RegionWelcomeConfigService {

    /** 欢迎语最大字数。 */
    public static final int WELCOME_TEXT_MAX = 500;
    /** 小程序标题最大 UTF-8 字节数。 */
    public static final int TITLE_MAX_BYTES = 64;
    /** 封面最大字节数（10MB）。 */
    public static final long COVER_MAX_BYTES = 10L * 1024 * 1024;
    /** 允许的封面扩展名。 */
    public static final Set<String> ALLOWED_COVER_EXT = Set.of("jpg", "jpeg", "png");
    /** 视频最大字节数（10MB）。 */
    public static final long VIDEO_MAX_BYTES = 10L * 1024 * 1024;
    /** 允许的视频扩展名。 */
    public static final Set<String> ALLOWED_VIDEO_EXT = Set.of("mp4");

    /** 企微临时素材有效期（3 天）。 */
    public static final Duration MINIPROGRAM_MEDIA_TTL = Duration.ofDays(3);
    /** 素材保温阈值（2 天）；age 小于该值视为新鲜，无需重传。 */
    public static final Duration MEDIA_WARM_AGE = Duration.ofDays(2);

    private static final String COVER_DIR = "mp-covers";
    private static final String VIDEO_DIR = "welcome-videos";

    /**
     * 素材新鲜度状态，供管理页以徽章展示。
     */
    public enum MediaStatus {
        VALID("有效", "bg-success"),
        EXPIRING("即将过期", "bg-warning text-dark"),
        EXPIRED("已过期", "bg-danger"),
        MISSING("缺失", "bg-secondary");

        public final String label;
        public final String cssClass;

        MediaStatus(String label, String cssClass) {
            this.label = label;
            this.cssClass = cssClass;
        }
    }

    private final RegionWelcomeConfigRepository repository;
    private final RegionWelcomeConfigSchoolRepository linkRepository;
    private final FileStorageService fileStorageService;
    private final WecomApiClient wecomApiClient;

    /** 表单携带的学校项（ID + 展示名）。 */
    public record SchoolRef(String schoolId, String schoolName) {}

    /**
     * 保存表单。
     *
     * @param regionCity     城市
     * @param regionDistrict 区县
     * @param welcomeText    覆盖用欢迎语
     * @param mpAppid        小程序 appid
     * @param mpPage         小程序落地页
     * @param mpTitle        小程序卡标题
     * @param enabled        启用开关，null 视为 true
     * @param cover          封面文件，可为空
     * @param video          视频文件，可为空
     * @param schools        关联学校列表，空表示区县通用
     */
    public record ConfigForm(String regionCity, String regionDistrict, String welcomeText,
                             String mpAppid, String mpPage, String mpTitle, Boolean enabled,
                             MultipartFile cover, MultipartFile video, List<SchoolRef> schools) {
    }

    /**
     * 保存结果。
     *
     * @param config            已落库的配置
     * @param mediaUploadFailed 企微素材预上传是否失败
     * @param videoUploadFailed 企微视频素材预上传是否失败
     */
    public record SaveResult(RegionWelcomeConfig config, boolean mediaUploadFailed,
                             boolean videoUploadFailed) {}

    // ==================== 增删改查 ====================

    public SaveResult create(ConfigForm rawForm) {
        ConfigForm form = normalize(rawForm);
        Boolean enabled = form.enabled() == null ? Boolean.TRUE : form.enabled();
        validateForCreate(form, enabled);

        RegionWelcomeConfig cfg = RegionWelcomeConfig.builder()
            .regionCity(form.regionCity())
            .regionDistrict(form.regionDistrict())
            .welcomeText(form.welcomeText())
            .mpAppid(form.mpAppid())
            .mpPage(form.mpPage())
            .mpTitle(form.mpTitle())
            .enabled(enabled)
            .build();

        boolean hasNewCover = hasCover(form.cover());
        if (hasNewCover) {
            FileStorageService.StoredImage image = storeCover(form.cover());
            cfg.setMpCoverUrl(image.url());
            cfg.setMpCoverKey(image.key());
        }

        boolean hasNewVideo = hasVideo(form.video());
        if (hasNewVideo) {
            FileStorageService.StoredFile video = storeVideo(form.video());
            cfg.setVideoUrl(video.url());
            cfg.setVideoKey(video.key());
        }

        cfg = saveConfig(cfg);
        replaceSchools(cfg.getId(), form.schools());

        boolean mediaUploadFailed = hasNewCover && !uploadMedia(cfg);
        boolean videoUploadFailed = hasNewVideo && !uploadVideoMedia(cfg);
        return new SaveResult(cfg, mediaUploadFailed, videoUploadFailed);
    }

    public SaveResult update(Long id, ConfigForm rawForm) {
        ConfigForm form = normalize(rawForm);
        RegionWelcomeConfig cfg = get(id);
        boolean effectiveEnabled = form.enabled() != null
            ? form.enabled() : Boolean.TRUE.equals(cfg.getEnabled());
        validateForUpdate(id, form, cfg, effectiveEnabled);

        boolean hasNewCover = hasCover(form.cover());
        String oldCoverKey = null;
        if (hasNewCover) {
            FileStorageService.StoredImage image = storeCover(form.cover());
            oldCoverKey = cfg.getMpCoverKey();
            cfg.setMpCoverUrl(image.url());
            cfg.setMpCoverKey(image.key());
        }

        boolean hasNewVideo = hasVideo(form.video());
        String oldVideoKey = null;
        if (hasNewVideo) {
            FileStorageService.StoredFile video = storeVideo(form.video());
            oldVideoKey = cfg.getVideoKey();
            cfg.setVideoUrl(video.url());
            cfg.setVideoKey(video.key());
        }

        cfg.setRegionCity(form.regionCity());
        cfg.setRegionDistrict(form.regionDistrict());
        cfg.setWelcomeText(form.welcomeText());
        cfg.setMpAppid(form.mpAppid());
        cfg.setMpPage(form.mpPage());
        cfg.setMpTitle(form.mpTitle());
        if (form.enabled() != null) {
            cfg.setEnabled(form.enabled());
        }

        cfg = saveConfig(cfg);
        replaceSchools(id, form.schools());

        if (oldCoverKey != null) {
            fileStorageService.deleteByKey(oldCoverKey);
        }
        if (hasNewVideo) {
            fileStorageService.deleteByKey(oldVideoKey);
        }

        boolean mediaUploadFailed = hasNewCover && !uploadMedia(cfg);
        boolean videoUploadFailed = hasNewVideo && !uploadVideoMedia(cfg);
        return new SaveResult(cfg, mediaUploadFailed, videoUploadFailed);
    }

    public void delete(Long id) {
        RegionWelcomeConfig cfg = get(id);
        linkRepository.deleteByConfigId(id);
        fileStorageService.deleteByKey(cfg.getMpCoverKey());
        fileStorageService.deleteByKey(cfg.getVideoKey());
        repository.delete(cfg);
    }

    /**
     * 仅重新上传当前封面素材，不改动其余字段。
     *
     * @return 无封面或上传失败返回 false，成功返回 true
     */
    public boolean reuploadCover(Long id) {
        RegionWelcomeConfig cfg = get(id);
        if (!hasText(cfg.getMpCoverKey())) {
            return false;
        }
        return uploadMedia(cfg);
    }

    /**
     * 仅重新上传当前视频素材，不改动其余字段。
     *
     * @return 无视频或上传失败返回 false，成功返回 true
     */
    public boolean reuploadVideo(Long id) {
        RegionWelcomeConfig cfg = get(id);
        if (!hasText(cfg.getVideoKey())) {
            return false;
        }
        return uploadVideoMedia(cfg);
    }

    /**
     * 仅移除当前欢迎视频：清空视频字段并删除 OSS 文件，不改动其余字段。
     *
     * @return 原本无视频返回 false，成功移除返回 true
     */
    public boolean removeVideo(Long id) {
        RegionWelcomeConfig cfg = get(id);
        if (!hasText(cfg.getVideoKey())) {
            return false;
        }
        String key = cfg.getVideoKey();
        cfg.setVideoKey(null);
        cfg.setVideoUrl(null);
        cfg.setVideoMediaId(null);
        cfg.setVideoMediaUploadedAt(null);
        saveConfig(cfg);
        fileStorageService.deleteByKey(key);
        return true;
    }

    public List<RegionWelcomeConfig> findAll() {
        return repository.findAllByOrderByRegionCityAscRegionDistrictAsc();
    }

    public RegionWelcomeConfig get(Long id) {
        return repository.findById(id)
            .orElseThrow(() -> new IllegalArgumentException("配置不存在"));
    }

    /** 批量取多条配置的学校行，列表页一次装配。 */
    public List<RegionWelcomeConfigSchool> schoolsOf(Collection<Long> configIds) {
        return linkRepository.findByConfigIdIn(configIds);
    }

    // ==================== 发送查询 ====================

    /** 发送查询结果：卡取命中的那一条，文案学校留空则回退区县。 */
    public record ResolvedWelcome(RegionWelcomeConfig cardConfig, String welcomeText) {}

    /**
     * 解析加好友应使用的欢迎语与小程序卡配置：学校专属配置优先、回退区县通用配置。
     *
     * <p>城市或区县 trim 后为空时直接返回空且不查库；查询异常按未命中处理并记录警告，
     * 不向上抛出，避免影响加好友主流程。</p>
     *
     * @param regionCity     城市
     * @param regionDistrict 区县
     * @param schoolId       学校ID，为空表示使用区县通用配置
     * @return 命中的配置与文案，未命中返回 empty
     */
    public Optional<ResolvedWelcome> resolve(String regionCity, String regionDistrict, String schoolId) {
        String city = trim(regionCity);
        String district = trim(regionDistrict);
        String sid = trimToEmpty(schoolId);
        if (!hasText(city) || !hasText(district)) {
            return Optional.empty();
        }
        try {
            RegionWelcomeConfig districtCfg = firstOrNull(
                repository.findDistrictGenericEnabled(city, district));
            RegionWelcomeConfig schoolCfg = hasText(sid)
                ? firstOrNull(repository.findEnabledBySchoolId(sid))
                : null;
            if (schoolCfg != null) {
                String text = hasText(schoolCfg.getWelcomeText())
                    ? schoolCfg.getWelcomeText()
                    : (districtCfg != null ? districtCfg.getWelcomeText() : null);
                return Optional.of(new ResolvedWelcome(schoolCfg, text));
            }
            if (districtCfg != null) {
                return Optional.of(new ResolvedWelcome(districtCfg, districtCfg.getWelcomeText()));
            }
            return Optional.empty();
        } catch (RuntimeException e) {
            log.warn("地区欢迎语解析失败: {}-{}-{}", city, district, sid, e);
            return Optional.empty();
        }
    }

    // ==================== 小程序卡附件 ====================

    /**
     * 构造企微小程序卡附件；任一必需项缺失或素材已超过有效期时返回 {@code null}，
     * 并按「是否意图配卡」分级记录日志：卡字段有填写记为 WARN，纯文本稳态记为 DEBUG。
     *
     * @param cfg 地区配置，可为 null
     * @return 满足条件返回 {@code {"msgtype":"miniprogram","miniprogram":{...}}}，否则 null
     */
    public Map<String, Object> buildMiniProgramAttachment(RegionWelcomeConfig cfg) {
        String reason = miniProgramUnavailableReason(cfg, LocalDateTime.now());
        if (reason != null) {
            String city = cfg == null ? null : cfg.getRegionCity();
            String district = cfg == null ? null : cfg.getRegionDistrict();
            if (cardIntended(cfg)) {
                log.warn("跳过小程序卡: {}-{}, 原因={}", city, district, reason);
            } else {
                log.debug("跳过小程序卡: {}-{}, 原因={}", city, district, reason);
            }
            return null;
        }
        Map<String, Object> inner = new LinkedHashMap<>();
        inner.put("title", cfg.getMpTitle());
        inner.put("appid", cfg.getMpAppid());
        inner.put("page", cfg.getMpPage());
        inner.put("pic_media_id", cfg.getMpPicMediaId());

        Map<String, Object> root = new LinkedHashMap<>();
        root.put("msgtype", "miniprogram");
        root.put("miniprogram", inner);
        return root;
    }

    /**
     * 返回附件不可用原因；可用时返回 {@code null}。素材有效期按「≤ 3 天」为界。
     */
    private static String miniProgramUnavailableReason(RegionWelcomeConfig cfg, LocalDateTime now) {
        if (cfg == null) {
            return "配置为空";
        }
        if (!Boolean.TRUE.equals(cfg.getEnabled())) {
            return "未启用";
        }
        if (!hasText(cfg.getMpAppid())) {
            return "缺少 appid";
        }
        if (!hasText(cfg.getMpPage())) {
            return "缺少 page";
        }
        if (!hasText(cfg.getMpTitle())) {
            return "缺少 title";
        }
        if (!hasText(cfg.getMpPicMediaId())) {
            return "缺少 pic_media_id";
        }
        if (cfg.getMpMediaUploadedAt() == null) {
            return "缺少素材上传时间";
        }
        if (cfg.getMpMediaUploadedAt().plus(MINIPROGRAM_MEDIA_TTL).isBefore(now)) {
            return "素材已超过有效期";
        }
        return null;
    }

    // ==================== 视频附件 ====================

    /**
     * 构造企微视频附件；未启用、缺 media_id 或素材已超过有效期时返回 {@code null}。
     *
     * <p>「未配视频」是正常的稳态，故不可用一律以 DEBUG 记录，不升级为 WARN。</p>
     *
     * @param cfg 地区配置，可为 null
     * @return 满足条件返回 {@code {"msgtype":"video","video":{"media_id":...}}}，否则 null
     */
    public Map<String, Object> buildVideoAttachment(RegionWelcomeConfig cfg) {
        String reason = videoUnavailableReason(cfg, LocalDateTime.now());
        if (reason != null) {
            String city = cfg == null ? null : cfg.getRegionCity();
            String district = cfg == null ? null : cfg.getRegionDistrict();
            log.debug("跳过视频附件: {}-{}, 原因={}", city, district, reason);
            return null;
        }
        Map<String, Object> inner = new LinkedHashMap<>();
        inner.put("media_id", cfg.getVideoMediaId());

        Map<String, Object> root = new LinkedHashMap<>();
        root.put("msgtype", "video");
        root.put("video", inner);
        return root;
    }

    /**
     * 返回视频附件不可用原因；可用时返回 {@code null}。素材有效期按「≤ 3 天」为界。
     */
    private static String videoUnavailableReason(RegionWelcomeConfig cfg, LocalDateTime now) {
        if (cfg == null) {
            return "配置为空";
        }
        if (!Boolean.TRUE.equals(cfg.getEnabled())) {
            return "未启用";
        }
        if (!hasText(cfg.getVideoMediaId())) {
            return "缺少 media_id";
        }
        if (cfg.getVideoMediaUploadedAt() == null) {
            return "缺少素材上传时间";
        }
        if (cfg.getVideoMediaUploadedAt().plus(MINIPROGRAM_MEDIA_TTL).isBefore(now)) {
            return "素材已超过有效期";
        }
        return null;
    }

    /**
     * 判断该配置行是否「意图」配置小程序卡：非空且至少填写了 appid/page/title/pic_media_id 之一。
     *
     * <p>用于区分「运营确实配了卡但不可用」（值得 WARN）与「纯文本覆盖、卡字段全空」的稳态（仅 DEBUG）。</p>
     */
    static boolean cardIntended(RegionWelcomeConfig cfg) {
        if (cfg == null) {
            return false;
        }
        return hasText(cfg.getMpAppid())
            || hasText(cfg.getMpPage())
            || hasText(cfg.getMpTitle())
            || hasText(cfg.getMpPicMediaId());
    }

    /**
     * 列表提示用：已启用但卡字段填了却没填全，或三项齐全却无封面 —— 这类配置发送时必被跳过。
     * 停用配置不发送卡片，不提示。
     */
    public boolean cardConfigIncomplete(RegionWelcomeConfig cfg) {
        if (cfg == null || !Boolean.TRUE.equals(cfg.getEnabled())) {
            return false;
        }
        int filled = (hasText(cfg.getMpAppid()) ? 1 : 0)
            + (hasText(cfg.getMpPage()) ? 1 : 0)
            + (hasText(cfg.getMpTitle()) ? 1 : 0);
        if (filled > 0 && filled < 3) {
            return true;
        }
        return filled == 3 && !hasText(cfg.getMpCoverKey());
    }

    // ==================== 素材状态 ====================

    /**
     * 计算素材新鲜度状态：无 media_id 或上传时间为空为 MISSING；
     * age &lt; 2 天为 VALID；≤ 3 天为 EXPIRING；否则 EXPIRED。
     *
     * @param cfg 地区配置，可为 null（视为 MISSING）
     * @return 素材状态
     */
    public MediaStatus mediaStatus(RegionWelcomeConfig cfg) {
        if (cfg == null || !hasText(cfg.getMpPicMediaId()) || cfg.getMpMediaUploadedAt() == null) {
            return MediaStatus.MISSING;
        }
        Duration age = Duration.between(cfg.getMpMediaUploadedAt(), LocalDateTime.now());
        if (age.toMillis() < MEDIA_WARM_AGE.toMillis()) {
            return MediaStatus.VALID;
        }
        if (age.toMillis() <= MINIPROGRAM_MEDIA_TTL.toMillis()) {
            return MediaStatus.EXPIRING;
        }
        return MediaStatus.EXPIRED;
    }

    /**
     * 计算视频素材新鲜度状态：无 media_id 或上传时间为空为 MISSING；
     * age &lt; 2 天为 VALID；≤ 3 天为 EXPIRING；否则 EXPIRED。
     *
     * @param cfg 地区配置，可为 null（视为 MISSING）
     * @return 视频素材状态
     */
    public MediaStatus videoMediaStatus(RegionWelcomeConfig cfg) {
        if (cfg == null || !hasText(cfg.getVideoMediaId()) || cfg.getVideoMediaUploadedAt() == null) {
            return MediaStatus.MISSING;
        }
        Duration age = Duration.between(cfg.getVideoMediaUploadedAt(), LocalDateTime.now());
        if (age.toMillis() < MEDIA_WARM_AGE.toMillis()) {
            return MediaStatus.VALID;
        }
        if (age.toMillis() <= MINIPROGRAM_MEDIA_TTL.toMillis()) {
            return MediaStatus.EXPIRING;
        }
        return MediaStatus.EXPIRED;
    }

    // ==================== 素材保温 ====================

    /**
     * 对已启用配置中，封面或视频素材临近/已过有效期的行重新上传。
     *
     * <p>封面与视频各自独立判定：</p>
     * <ul>
     *   <li>封面：仅当「意图配卡」且有封面 key，且上传时间为空或早于 {@code now-2d}；</li>
     *   <li>视频：仅当有视频 key，且上传时间为空或早于 {@code now-2d}。</li>
     * </ul>
     * <p>单一组合失败只计数并记录错误，不中断整批也不向上抛出。</p>
     *
     * @return 重传失败的数量
     */
    public int warmExpiredMedia() {
        int failed = 0;
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime threshold = now.minus(MEDIA_WARM_AGE);
        for (RegionWelcomeConfig cfg : repository.findByEnabledTrue()) {
            if (cardIntended(cfg) && hasText(cfg.getMpCoverKey())) {
                LocalDateTime uploadedAt = cfg.getMpMediaUploadedAt();
                if (uploadedAt == null || uploadedAt.isBefore(threshold)) {
                    if (!uploadMedia(cfg)) {
                        failed++;
                        log.error("地区欢迎语封面素材保温失败: {}-{}",
                            cfg.getRegionCity(), cfg.getRegionDistrict());
                    }
                }
            }
            if (hasText(cfg.getVideoKey())) {
                LocalDateTime uploadedAt = cfg.getVideoMediaUploadedAt();
                if (uploadedAt == null || uploadedAt.isBefore(threshold)) {
                    if (!uploadVideoMedia(cfg)) {
                        failed++;
                        log.error("地区欢迎语视频素材保温失败: {}-{}",
                            cfg.getRegionCity(), cfg.getRegionDistrict());
                    }
                }
            }
        }
        return failed;
    }

    // ==================== 素材预上传 ====================

    /**
     * 按当前封面 key 读取字节并上传企微临时素材；失败时清空 media 字段并落库，不抛异常。
     *
     * @return 上传成功返回 true
     */
    private boolean uploadMedia(RegionWelcomeConfig cfg) {
        byte[] bytes = fileStorageService.readBytesByKey(cfg.getMpCoverKey());
        if (bytes == null) {
            cfg.setMpPicMediaId(null);
            cfg.setMpMediaUploadedAt(null);
            repository.save(cfg);
            return false;
        }
        try {
            String mediaId = wecomApiClient.uploadMediaImage(bytes, coverFilename(cfg.getMpCoverKey()));
            cfg.setMpPicMediaId(mediaId);
            cfg.setMpMediaUploadedAt(LocalDateTime.now());
            repository.save(cfg);
            return true;
        } catch (RuntimeException e) {
            log.warn("封面素材上传失败，已清空 media 字段: key={}", cfg.getMpCoverKey(), e);
            cfg.setMpPicMediaId(null);
            cfg.setMpMediaUploadedAt(null);
            repository.save(cfg);
            return false;
        }
    }

    /**
     * 按当前视频 key 读取字节并上传企微视频临时素材；失败时清空 media 字段并落库，不抛异常。
     *
     * @return 上传成功返回 true
     */
    private boolean uploadVideoMedia(RegionWelcomeConfig cfg) {
        byte[] bytes = fileStorageService.readBytesByKey(cfg.getVideoKey());
        if (bytes == null) {
            cfg.setVideoMediaId(null);
            cfg.setVideoMediaUploadedAt(null);
            repository.save(cfg);
            return false;
        }
        try {
            String mediaId = wecomApiClient.uploadMediaVideo(bytes, coverFilename(cfg.getVideoKey()));
            cfg.setVideoMediaId(mediaId);
            cfg.setVideoMediaUploadedAt(LocalDateTime.now());
            repository.save(cfg);
            return true;
        } catch (RuntimeException e) {
            log.warn("视频素材上传失败，已清空 media 字段: key={}", cfg.getVideoKey(), e);
            cfg.setVideoMediaId(null);
            cfg.setVideoMediaUploadedAt(null);
            repository.save(cfg);
            return false;
        }
    }

    private RegionWelcomeConfig saveConfig(RegionWelcomeConfig cfg) {
        try {
            return repository.save(cfg);
        } catch (DataIntegrityViolationException e) {
            throw new IllegalArgumentException("该区县已存在配置", e);
        }
    }

    /**
     * 重设某条配置的学校行：先清空旧行，再写入新行（空列表 = 区县通用）。
     */
    private void replaceSchools(Long configId, List<SchoolRef> schools) {
        linkRepository.deleteByConfigId(configId);
        if (schools == null || schools.isEmpty()) {
            return;
        }
        List<RegionWelcomeConfigSchool> rows = schools.stream()
            .map(s -> RegionWelcomeConfigSchool.builder()
                .configId(configId)
                .schoolId(s.schoolId())
                .schoolName(s.schoolName())
                .build())
            .toList();
        linkRepository.saveAll(rows);
    }

    // ==================== 校验 ====================

    private void validateForCreate(ConfigForm form, boolean enabled) {
        validateRequired(form);
        validateSchoolScope(null, form);
        validateText(form);
        validateCover(form.cover());
        validateVideo(form.video());
        validateMiniProgramGroup(form, false, enabled);
    }

    private void validateForUpdate(Long id, ConfigForm form, RegionWelcomeConfig existing,
                                   boolean effectiveEnabled) {
        validateRequired(form);
        validateSchoolScope(id, form);
        validateText(form);
        validateCover(form.cover());
        validateVideo(form.video());
        validateMiniProgramGroup(form, hasText(existing.getMpCoverKey()), effectiveEnabled);
    }

    /**
     * 学校作用域校验：不挂学校时同区县至多一条通用配置；
     * 挂学校时每校全局至多隶属于一条配置（编辑时排除自身）。
     */
    private void validateSchoolScope(Long excludeId, ConfigForm form) {
        if (form.schools().isEmpty()) {
            if (repository.countDistrictGeneric(form.regionCity(), form.regionDistrict(), excludeId) > 0) {
                throw new IllegalArgumentException("该区县已存在配置");
            }
            return;
        }
        for (SchoolRef ref : form.schools()) {
            boolean claimed = excludeId == null
                ? linkRepository.existsBySchoolId(ref.schoolId())
                : linkRepository.existsBySchoolIdAndConfigIdNot(ref.schoolId(), excludeId);
            if (claimed) {
                throw new IllegalArgumentException("该学校已存在配置：" + ref.schoolName());
            }
        }
    }

    private void validateRequired(ConfigForm form) {
        if (!hasText(form.regionCity()) || !hasText(form.regionDistrict())) {
            throw new IllegalArgumentException("城市和区县不能为空");
        }
    }

    /**
     * 小程序卡三字段（AppID / 标题 / 页面路径）采用「要么全空、要么全填」：
     * 全空视为纯文字覆盖；只填部分会导致发送时整张卡被静默跳过，故直接拒绝。
     * 停用配置不发送小程序卡，因此允许暂存不完整字段，方便紧急关停。
     * 配卡时还必须能拿到封面：新建须本次上传，编辑可沿用已有封面。
     */
    private void validateMiniProgramGroup(ConfigForm form, boolean hasExistingCover, boolean enabled) {
        if (!enabled) {
            return;
        }
        boolean appid = hasText(form.mpAppid());
        boolean page = hasText(form.mpPage());
        boolean title = hasText(form.mpTitle());
        if (!appid && !page && !title) {
            return;
        }
        if (!appid || !page || !title) {
            throw new IllegalArgumentException(
                "配小程序卡时，AppID、标题、页面路径必须同时填写；若只覆盖欢迎语，请将三项都留空");
        }
        if (!form.mpAppid().matches("wx[0-9A-Za-z]{16}")) {
            throw new IllegalArgumentException("小程序 AppID 格式不正确（应为 wx 开头的 18 位字符）");
        }
        if (!hasCover(form.cover()) && !hasExistingCover) {
            throw new IllegalArgumentException("配小程序卡时必须上传封面图");
        }
    }

    private void validateText(ConfigForm form) {
        if (form.welcomeText() != null && form.welcomeText().length() > WELCOME_TEXT_MAX) {
            throw new IllegalArgumentException("欢迎语不能超过 " + WELCOME_TEXT_MAX + " 字");
        }
        if (form.mpTitle() != null
                && form.mpTitle().getBytes(StandardCharsets.UTF_8).length > TITLE_MAX_BYTES) {
            throw new IllegalArgumentException("小程序标题不能超过 " + TITLE_MAX_BYTES + " 字节");
        }
    }

    private void validateCover(MultipartFile cover) {
        if (!hasCover(cover)) {
            return;
        }
        String ext = extractExtension(cover.getOriginalFilename());
        if (!ALLOWED_COVER_EXT.contains(ext)) {
            throw new IllegalArgumentException("封面仅支持 jpg/jpeg/png 格式");
        }
        if (cover.getSize() > COVER_MAX_BYTES) {
            throw new IllegalArgumentException("封面不能超过 10MB");
        }
    }

    private void validateVideo(MultipartFile video) {
        if (!hasVideo(video)) {
            return;
        }
        String ext = extractExtension(video.getOriginalFilename());
        if (!ALLOWED_VIDEO_EXT.contains(ext)) {
            throw new IllegalArgumentException("视频仅支持 mp4 格式");
        }
        if (video.getSize() > VIDEO_MAX_BYTES) {
            throw new IllegalArgumentException("视频不能超过 10MB");
        }
    }

    // ==================== 工具 ====================

    private static ConfigForm normalize(ConfigForm form) {
        return new ConfigForm(
            trim(form.regionCity()),
            trim(form.regionDistrict()),
            blankToNull(trim(form.welcomeText())),
            blankToNull(trim(form.mpAppid())),
            blankToNull(trim(form.mpPage())),
            blankToNull(trim(form.mpTitle())),
            form.enabled(),
            form.cover(),
            form.video(),
            normalizeSchools(form.schools())
        );
    }

    /**
     * 去空白、去重（按 schoolId）后的学校列表；学校名为空时退回 schoolId，满足子表 NOT NULL。
     */
    private static List<SchoolRef> normalizeSchools(List<SchoolRef> schools) {
        if (schools == null || schools.isEmpty()) {
            return List.of();
        }
        Map<String, SchoolRef> byId = new LinkedHashMap<>();
        for (SchoolRef ref : schools) {
            if (ref == null) {
                continue;
            }
            String sid = trimToEmpty(ref.schoolId());
            if (sid.isEmpty()) {
                continue;
            }
            String name = trim(ref.schoolName());
            if (name == null || name.isEmpty()) {
                name = sid;
            }
            byId.put(sid, new SchoolRef(sid, name));
        }
        return List.copyOf(byId.values());
    }

    private static RegionWelcomeConfig firstOrNull(List<RegionWelcomeConfig> list) {
        return (list == null || list.isEmpty()) ? null : list.get(0);
    }

    private FileStorageService.StoredFile storeVideo(MultipartFile video) {
        try {
            FileStorageService.StoredFile stored = fileStorageService.storeVideo(video, VIDEO_DIR);
            if (stored == null) {
                throw new IllegalArgumentException("视频保存失败: 文件为空");
            }
            return stored;
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("视频保存失败: " + e.getMessage(), e);
        }
    }

    private FileStorageService.StoredImage storeCover(MultipartFile cover) {
        try {
            FileStorageService.StoredImage image = fileStorageService.storeWithKey(cover, COVER_DIR);
            if (image == null) {
                throw new IllegalArgumentException("封面保存失败: 文件为空");
            }
            return image;
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("封面保存失败: " + e.getMessage(), e);
        }
    }

    private static String coverFilename(String coverKey) {
        int idx = coverKey.lastIndexOf('/');
        return idx >= 0 ? coverKey.substring(idx + 1) : coverKey;
    }

    private static String extractExtension(String filename) {
        if (filename == null) {
            return "";
        }
        int idx = filename.lastIndexOf('.');
        if (idx < 0) {
            return "";
        }
        return filename.substring(idx + 1).toLowerCase(Locale.ROOT);
    }

    private static String trim(String s) {
        return s == null ? null : s.trim();
    }

    private static String trimToEmpty(String s) {
        return s == null ? "" : s.trim();
    }

    private static String blankToNull(String s) {
        return (s == null || s.isEmpty()) ? null : s;
    }

    private static boolean hasText(String s) {
        return s != null && !s.isBlank();
    }

    private static boolean hasCover(MultipartFile cover) {
        return cover != null && !cover.isEmpty();
    }

    private static boolean hasVideo(MultipartFile video) {
        return video != null && !video.isEmpty();
    }
}
