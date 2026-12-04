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

    /** 存储家长签字图（PNG 字节）。OSS 未启用时抛异常。 */
    public FileStorageService.StoredFile storeSignature(byte[] png) {
        requireOss();
        return fileStorage.storeGeneratedFile(png, DIR_SIGNATURE, "png");
    }

    /** 存储生成的归档 PDF（字节）。OSS 未启用时抛异常。 */
    public FileStorageService.StoredFile storePdf(byte[] pdf) {
        requireOss();
        return fileStorage.storeGeneratedFile(pdf, DIR_PDF, "pdf");
    }

    /** 存储运营上传的目录 PDF。OSS 未启用时抛异常。 */
    public FileStorageService.StoredFile storeCatalog(MultipartFile pdf) {
        requireOss();
        return fileStorage.storeDocument(pdf, DIR_CATALOG);
    }

    /** 按存储键读取文书字节，直接委托 {@link FileStorageService}。 */
    public byte[] readByKey(String key) {
        return fileStorage.readBytesByKey(key);
    }

    /** 按存储键删除文书，直接委托 {@link FileStorageService}。 */
    public void deleteByKey(String key) {
        fileStorage.deleteByKey(key);
    }

    private void requireOss() {
        if (!fileStorage.ossEnabled()) {
            throw new DocStorageUnavailableException("文书存储未启用 OSS，禁止本地回退");
        }
    }
}
