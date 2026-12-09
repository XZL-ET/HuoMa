package com.bookstore.qrcode.service;

import com.aliyun.oss.OSS;
import com.aliyun.oss.OSSClientBuilder;
import com.aliyun.oss.model.OSSObject;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * 图片存储统一入口：封面图 / 表单卡片图。
 * <p>
 * 配置了阿里云 OSS（endpoint + accessKey + bucket 均非空）时，上传返回 OSS 公网绝对 URL，
 * 删除按对象存储清理；否则回退本地磁盘（返回相对路径 {@code /uploads/...}），
 * 保证本地开发与测试环境无需 OSS 凭据即可运行。
 * </p>
 */
@Slf4j
@Service
public class FileStorageService {

    private static final Set<String> ALLOWED_EXT = Set.of("png", "jpg", "jpeg", "gif", "webp");
    private static final Set<String> DOC_ALLOWED_EXT = Set.of("pdf", "png", "jpg", "jpeg");
    private static final Set<String> VIDEO_ALLOWED_EXT = Set.of("mp4");

    @Value("${oss.endpoint:}")
    private String ossEndpoint;
    @Value("${oss.access-key-id:}")
    private String ossAccessKeyId;
    @Value("${oss.access-key-secret:}")
    private String ossAccessKeySecret;
    @Value("${oss.bucket:}")
    private String ossBucket;
    @Value("${oss.public-base-url:}")
    private String ossPublicBaseUrl;

    @Value("${upload.card-pic-dir:./data/uploads/card-pics}")
    private String cardPicDir;
    @Value("${upload.grade-cover-dir:./data/uploads/grade-covers}")
    private String gradeCoverDir;
    @Value("${upload.mp-covers-dir:./data/uploads/mp-covers}")
    private String mpCoverDir;
    @Value("${upload.doc-pdf-dir:./data/uploads/doc-pdfs}")
    private String docPdfDir;
    @Value("${upload.doc-signature-dir:./data/uploads/doc-signatures}")
    private String docSignatureDir;
    @Value("${upload.doc-catalog-dir:./data/uploads/doc-catalogs}")
    private String docCatalogDir;
    @Value("${upload.welcome-videos-dir:./data/uploads/welcome-videos}")
    private String welcomeVideosDir;

    /** 存储结果：访问 URL 与存储键（{@code dirKey + "/" + filename}）。 */
    public record StoredImage(String url, String key) {}

    /** 通用存储结果：访问 URL 与存储键（{@code dirKey + "/" + filename}）。 */
    public record StoredFile(String url, String key) {}

    public boolean ossEnabled() {
        return hasText(ossEndpoint) && hasText(ossAccessKeyId)
            && hasText(ossAccessKeySecret) && hasText(ossBucket);
    }

    /**
     * 存储图片，返回访问 URL（OSS 绝对 URL 或本地相对路径）。空文件返回 null。
     *
     * @param dirKey 逻辑目录：{@code "card-pics"} / {@code "grade-covers"} / {@code "mp-covers"}
     */
    public String store(MultipartFile file, String dirKey) {
        StoredImage stored = storeWithKey(file, dirKey);
        return stored == null ? null : stored.url();
    }

    /**
     * 存储图片，返回访问 URL 与存储键 {@code dirKey + "/" + filename}。空文件返回 null。
     * 存储键可用于后续 {@link #readBytesByKey}/{@link #deleteByKey}，无需解析 URL。
     */
    public StoredImage storeWithKey(MultipartFile file, String dirKey) {
        if (file == null || file.isEmpty()) return null;
        StoredFile stored = storeAny(file, dirKey, ALLOWED_EXT, "图片");
        return new StoredImage(stored.url(), stored.key());
    }

    /**
     * 存储运营上传的文书（目录 PDF 等），允许扩展名 {@code pdf/png/jpg/jpeg}。空文件返回 null。
     *
     * @param dirKey 逻辑目录：{@code "doc-pdfs"} / {@code "doc-signatures"} / {@code "doc-catalogs"}
     */
    public StoredFile storeDocument(MultipartFile file, String dirKey) {
        if (file == null || file.isEmpty()) return null;
        return storeAny(file, dirKey, DOC_ALLOWED_EXT, "文件");
    }

    /**
     * 存储地区欢迎语原生视频（仅 {@code mp4}）。空文件返回 null。
     * <p>
     * 逻辑目录键固定为 {@code "welcome-videos"}，返回存储键 {@code dirKey + "/" + filename}。
     *
     * @param dirKey 逻辑目录：{@code "welcome-videos"}
     */
    public StoredFile storeVideo(MultipartFile file, String dirKey) {
        if (file == null || file.isEmpty()) return null;
        return storeAny(file, dirKey, VIDEO_ALLOWED_EXT, "视频");
    }

    /**
     * 存储服务端生成的文件（签字 PNG、归档 PDF 等），允许扩展名 {@code pdf/png/jpg/jpeg}。
     * 空字节返回 null。
     *
     * @param dirKey 逻辑目录：{@code "doc-pdfs"} / {@code "doc-signatures"} / {@code "doc-catalogs"}
     * @param ext    文件扩展名（不含点）
     */
    public StoredFile storeGeneratedFile(byte[] bytes, String dirKey, String ext) {
        if (bytes == null || bytes.length == 0) return null;
        return storeBytes(bytes, dirKey, ext);
    }

    private StoredFile storeBytes(byte[] bytes, String dirKey, String ext) {
        try {
            String normalized = ext == null ? "" : ext.toLowerCase(Locale.ROOT);
            if (!DOC_ALLOWED_EXT.contains(normalized)) {
                throw new RuntimeException("不支持的文件格式: " + normalized);
            }
            String filename = UUID.randomUUID().toString().substring(0, 8) + "." + normalized;
            String objectKey = dirKey + "/" + filename;
            if (ossEnabled()) {
                storeBytesToOss(bytes, objectKey);
                String url = publicBaseUrl() + "/" + objectKey;
                log.info("文件已上传 OSS: {}", url);
                return new StoredFile(url, objectKey);
            }
            String url = storeBytesToLocal(bytes, dirKey, filename);
            return new StoredFile(url, objectKey);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            log.error("生成文件存储失败", e);
            throw new RuntimeException("生成文件存储失败: " + e.getMessage(), e);
        }
    }

    private StoredFile storeAny(MultipartFile file, String dirKey, Set<String> allowedExt, String label) {
        try {
            String ext = extractExt(file.getOriginalFilename());
            if (!allowedExt.contains(ext)) {
                throw new RuntimeException("不支持的" + label + "格式: " + ext);
            }
            String filename = UUID.randomUUID().toString().substring(0, 8) + "." + ext;
            String objectKey = dirKey + "/" + filename;
            if (ossEnabled()) {
                storeToOss(file, objectKey);
                String url = publicBaseUrl() + "/" + objectKey;
                log.info("文件已上传 OSS: {}", url);
                return new StoredFile(url, objectKey);
            }
            String url = storeToLocal(file, dirKey, filename);
            return new StoredFile(url, objectKey);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            log.error("文件上传失败", e);
            throw new RuntimeException("文件上传失败: " + e.getMessage(), e);
        }
    }

    /**
     * 按存储键读取字节。键为空或文件不存在返回 {@code null}，读取失败也返回 {@code null}。
     */
    public byte[] readBytesByKey(String key) {
        if (!hasText(key)) return null;
        try {
            if (ossEnabled()) {
                return readFromOss(key);
            }
            Path path = resolveLocalPath(key);
            if (path == null || !Files.exists(path)) return null;
            return Files.readAllBytes(path);
        } catch (Exception e) {
            log.warn("读取图片文件失败: {}", key, e);
            return null;
        }
    }

    /**
     * 按存储键删除。失败仅告警不抛，与 {@link #delete(String)} 语义一致。
     */
    public void deleteByKey(String key) {
        if (!hasText(key)) return;
        try {
            if (ossEnabled()) {
                deleteOssObject(key);
            } else {
                Path path = resolveLocalPath(key);
                if (path != null) Files.deleteIfExists(path);
            }
        } catch (Exception e) {
            log.warn("删除图片文件失败: {}", key, e);
        }
    }

    /**
     * 删除图片。URL 以 {@code http} 开头按 OSS 对象删，否则按本地文件删；失败仅告警不抛。
     */
    public void delete(String url) {
        if (!hasText(url)) return;
        try {
            if (url.startsWith("http")) {
                deleteFromOss(url);
            } else {
                deleteFromLocal(url);
            }
        } catch (Exception e) {
            log.warn("删除图片文件失败: {}", url, e);
        }
    }

    // ==================== OSS ====================

    private String publicBaseUrl() {
        if (hasText(ossPublicBaseUrl)) return ossPublicBaseUrl.replaceAll("/+$", "");
        return "https://" + ossBucket + "." + ossEndpoint;
    }

    private void storeToOss(MultipartFile file, String objectKey) throws Exception {
        OSS oss = buildClient();
        try (InputStream in = file.getInputStream()) {
            oss.putObject(ossBucket, objectKey, in);
        } finally {
            oss.shutdown();
        }
    }

    private void storeBytesToOss(byte[] bytes, String objectKey) throws Exception {
        OSS oss = buildClient();
        try (InputStream in = new ByteArrayInputStream(bytes)) {
            oss.putObject(ossBucket, objectKey, in);
        } finally {
            oss.shutdown();
        }
    }

    private byte[] readFromOss(String objectKey) throws Exception {
        OSS oss = buildClient();
        try {
            OSSObject obj = oss.getObject(ossBucket, objectKey);
            if (obj == null) return null;
            try (InputStream in = obj.getObjectContent()) {
                return in.readAllBytes();
            }
        } finally {
            oss.shutdown();
        }
    }

    private void deleteFromOss(String url) throws Exception {
        String objectKey = new URI(url).getPath().replaceFirst("^/", "");
        deleteOssObject(objectKey);
    }

    private void deleteOssObject(String objectKey) throws Exception {
        OSS oss = buildClient();
        try {
            oss.deleteObject(ossBucket, objectKey);
        } finally {
            oss.shutdown();
        }
    }

    private OSS buildClient() {
        return new OSSClientBuilder().build(ossEndpoint, ossAccessKeyId, ossAccessKeySecret);
    }

    // ==================== 本地 fallback ====================

    private String localDir(String dirKey) {
        if ("card-pics".equals(dirKey)) return cardPicDir;
        if ("mp-covers".equals(dirKey)) return mpCoverDir;
        if ("doc-pdfs".equals(dirKey)) return docPdfDir;
        if ("doc-signatures".equals(dirKey)) return docSignatureDir;
        if ("doc-catalogs".equals(dirKey)) return docCatalogDir;
        if ("welcome-videos".equals(dirKey)) return welcomeVideosDir;
        return gradeCoverDir;
    }

    /**
     * 将存储键 {@code dirKey/filename} 解析为本地文件路径，非法键（缺目录段、含嵌套、越权）返回 {@code null}。
     */
    private Path resolveLocalPath(String key) {
        int idx = key.indexOf('/');
        if (idx <= 0 || idx == key.length() - 1) return null;
        String dirKey = key.substring(0, idx);
        String filename = key.substring(idx + 1);
        if (filename.contains("/")) return null;
        Path dir = Path.of(localDir(dirKey)).toAbsolutePath().normalize();
        Path resolved = dir.resolve(filename).normalize();
        return resolved.startsWith(dir) ? resolved : null;
    }

    private String storeToLocal(MultipartFile file, String dirKey, String filename) throws Exception {
        Path dir = Path.of(localDir(dirKey)).toAbsolutePath().normalize();
        Files.createDirectories(dir);
        Path target = dir.resolve(filename);
        file.transferTo(target.toFile());
        log.info("文件已保存本地: {}", target);
        return "/uploads/" + dirKey + "/" + filename;
    }

    private String storeBytesToLocal(byte[] bytes, String dirKey, String filename) throws Exception {
        Path dir = Path.of(localDir(dirKey)).toAbsolutePath().normalize();
        Files.createDirectories(dir);
        Path target = dir.resolve(filename);
        Files.write(target, bytes);
        log.info("生成文件已保存本地: {}", target);
        return "/uploads/" + dirKey + "/" + filename;
    }

    private void deleteFromLocal(String url) throws Exception {
        String filename = url.substring(url.lastIndexOf('/') + 1);
        String dirKey = url.contains("/card-pics/") ? "card-pics" : "grade-covers";
        Path dir = Path.of(localDir(dirKey)).toAbsolutePath().normalize();
        Files.deleteIfExists(dir.resolve(filename));
    }

    // ==================== 工具 ====================

    private String extractExt(String originalName) {
        if (originalName == null || !originalName.contains(".")) return "";
        return originalName.substring(originalName.lastIndexOf('.') + 1)
            .toLowerCase(Locale.ROOT);
    }

    private static boolean hasText(String s) {
        return s != null && !s.isBlank();
    }
}
