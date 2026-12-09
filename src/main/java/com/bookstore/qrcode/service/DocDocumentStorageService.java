package com.bookstore.qrcode.service;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

/**
 * 文书文件存储入口：签字图 / PDF / 目录 PDF。
 * <p>
 * 生产为双节点 ALB 架构、无共享本地磁盘，故签字图与 PDF 必须存 OSS。
 * 每次写入前检查 {@link FileStorageService#ossEnabled()}，未启用时抛
 * {@link DocStorageUnavailableException}，绝不回退本地磁盘。
 * </p>
 *
 * @author Bookstore Dev
 * @since 2026-12-04
 */
@Service
@RequiredArgsConstructor
public class DocDocumentStorageService {

    static final String DIR_PDF = "doc-pdfs";
    static final String DIR_SIGNATURE = "doc-signatures";
    static final String DIR_CATALOG = "doc-catalogs";

    private final FileStorageService fileStorage;

    /**
     * 存储家长签字图（PNG 字节）。空输入抛 {@link IllegalArgumentException}；OSS 未启用时抛异常。
     * <p>本方法返回非可选的 {@link FileStorageService.StoredFile}，故空输入在边界处显式拒绝，
     * 避免向下层 {@link FileStorageService#storeGeneratedFile} 传导出 {@code null} 破坏契约。</p>
     */
    public FileStorageService.StoredFile storeSignature(byte[] png) {
        requireNonEmpty(png, "签字图");
        requireOss();
        return fileStorage.storeGeneratedFile(png, DIR_SIGNATURE, "png");
    }

    /** 存储生成的归档 PDF（字节）。空输入抛 {@link IllegalArgumentException}；OSS 未启用时抛异常。 */
    public FileStorageService.StoredFile storePdf(byte[] pdf) {
        requireNonEmpty(pdf, "归档 PDF");
        requireOss();
        return fileStorage.storeGeneratedFile(pdf, DIR_PDF, "pdf");
    }

    /** 存储运营上传的目录 PDF。空输入抛 {@link IllegalArgumentException}；OSS 未启用时抛异常。 */
    public FileStorageService.StoredFile storeCatalog(MultipartFile pdf) {
        if (pdf == null || pdf.isEmpty()) {
            throw new IllegalArgumentException("目录文件为空，拒绝存储");
        }
        requireOss();
        return fileStorage.storeDocument(pdf, DIR_CATALOG);
    }

    /** 存储目录 PDF（字节）。空输入抛 {@link IllegalArgumentException}；OSS 未启用时抛异常。 */
    public FileStorageService.StoredFile storeCatalog(byte[] pdf) {
        requireNonEmpty(pdf, "目录文件");
        requireOss();
        return fileStorage.storeGeneratedFile(pdf, DIR_CATALOG, "pdf");
    }

    /** 存储目录图片（PDF 转出的 PNG 或运营直接上传的 JPG/PNG），扩展名须为 png/jpg/jpeg。 */
    public FileStorageService.StoredFile storeCatalogImage(byte[] image, String ext) {
        requireNonEmpty(image, "目录图片");
        String normalized = ext == null ? "" : ext.toLowerCase(java.util.Locale.ROOT);
        if (!java.util.Set.of("png", "jpg", "jpeg").contains(normalized)) {
            throw new IllegalArgumentException("目录图片格式不支持: " + normalized);
        }
        requireOss();
        return fileStorage.storeGeneratedFile(image, DIR_CATALOG, normalized);
    }

    /** 校验文书存储可用；OSS 未启用时抛 {@link DocStorageUnavailableException}。 */
    public void ensureAvailable() {
        requireOss();
    }

    /** 按存储键读取文书字节，直接委托 {@link FileStorageService}。 */
    public byte[] readByKey(String key) {
        return fileStorage.readBytesByKey(key);
    }

    /** 按存储键删除文书，直接委托 {@link FileStorageService}。 */
    public void deleteByKey(String key) {
        fileStorage.deleteByKey(key);
    }

    private static void requireNonEmpty(byte[] bytes, String label) {
        if (bytes == null || bytes.length == 0) {
            throw new IllegalArgumentException(label + "内容为空，拒绝存储");
        }
    }

    private void requireOss() {
        if (!fileStorage.ossEnabled()) {
            throw new DocStorageUnavailableException("文书存储未启用 OSS，禁止本地回退");
        }
    }
}
