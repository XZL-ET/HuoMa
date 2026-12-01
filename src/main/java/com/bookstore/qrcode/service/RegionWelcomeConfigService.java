package com.bookstore.qrcode.service;

import com.bookstore.qrcode.entity.RegionWelcomeConfig;
import com.bookstore.qrcode.repository.RegionWelcomeConfigRepository;
import com.bookstore.qrcode.wecom.WecomApiClient;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 地区欢迎语与小程序卡配置服务：校验、增删改，以及保存时立即预上传企微图片素材。
 *
 * <p>刻意不在类上加 {@code @Transactional}：封面与字段需要先落库，
 * 即便后续企微素材上传失败，用户仍可通过「重新上传封面」补传，而不会整体回滚。</p>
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

    private static final String COVER_DIR = "mp-covers";

    private final RegionWelcomeConfigRepository repository;
    private final FileStorageService fileStorageService;
    private final WecomApiClient wecomApiClient;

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
     */
    public record ConfigForm(String regionCity, String regionDistrict, String welcomeText,
                             String mpAppid, String mpPage, String mpTitle, Boolean enabled,
                             MultipartFile cover) {}

    /**
     * 保存结果。
     *
     * @param config            已落库的配置
     * @param mediaUploadFailed 企微素材预上传是否失败
     */
    public record SaveResult(RegionWelcomeConfig config, boolean mediaUploadFailed) {}

    // ==================== 增删改查 ====================

    public SaveResult create(ConfigForm rawForm) {
        ConfigForm form = normalize(rawForm);
        validateForCreate(form);

        Boolean enabled = form.enabled() == null ? Boolean.TRUE : form.enabled();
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

        cfg = saveConfig(cfg);

        boolean mediaUploadFailed = hasNewCover && !uploadMedia(cfg);
        return new SaveResult(cfg, mediaUploadFailed);
    }

    public SaveResult update(Long id, ConfigForm rawForm) {
        ConfigForm form = normalize(rawForm);
        validateForUpdate(id, form);

        RegionWelcomeConfig cfg = get(id);

        boolean hasNewCover = hasCover(form.cover());
        String oldCoverKey = null;
        if (hasNewCover) {
            FileStorageService.StoredImage image = storeCover(form.cover());
            oldCoverKey = cfg.getMpCoverKey();
            cfg.setMpCoverUrl(image.url());
            cfg.setMpCoverKey(image.key());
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

        if (oldCoverKey != null) {
            fileStorageService.deleteByKey(oldCoverKey);
        }

        boolean mediaUploadFailed = hasNewCover && !uploadMedia(cfg);
        return new SaveResult(cfg, mediaUploadFailed);
    }

    public void delete(Long id) {
        RegionWelcomeConfig cfg = get(id);
        fileStorageService.deleteByKey(cfg.getMpCoverKey());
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

    public List<RegionWelcomeConfig> findAll() {
        return repository.findAllByOrderByRegionCityAscRegionDistrictAsc();
    }

    public RegionWelcomeConfig get(Long id) {
        return repository.findById(id)
            .orElseThrow(() -> new IllegalArgumentException("配置不存在"));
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

    private RegionWelcomeConfig saveConfig(RegionWelcomeConfig cfg) {
        try {
            return repository.save(cfg);
        } catch (DataIntegrityViolationException e) {
            throw new IllegalArgumentException("该区县已存在配置", e);
        }
    }

    // ==================== 校验 ====================

    private void validateForCreate(ConfigForm form) {
        validateRequired(form);
        if (repository.existsByRegionCityAndRegionDistrict(form.regionCity(), form.regionDistrict())) {
            throw new IllegalArgumentException("该区县已存在配置");
        }
        validateText(form);
        validateCover(form.cover());
    }

    private void validateForUpdate(Long id, ConfigForm form) {
        validateRequired(form);
        if (repository.existsByRegionCityAndRegionDistrictAndIdNot(
                form.regionCity(), form.regionDistrict(), id)) {
            throw new IllegalArgumentException("该区县已存在配置");
        }
        validateText(form);
        validateCover(form.cover());
    }

    private void validateRequired(ConfigForm form) {
        if (!hasText(form.regionCity()) || !hasText(form.regionDistrict())) {
            throw new IllegalArgumentException("城市和区县不能为空");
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
            form.cover()
        );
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

    private static String blankToNull(String s) {
        return (s == null || s.isEmpty()) ? null : s;
    }

    private static boolean hasText(String s) {
        return s != null && !s.isBlank();
    }

    private static boolean hasCover(MultipartFile cover) {
        return cover != null && !cover.isEmpty();
    }
}
