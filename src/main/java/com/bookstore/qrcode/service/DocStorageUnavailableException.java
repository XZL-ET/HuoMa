package com.bookstore.qrcode.service;

/**
 * 文书存储不可用：签字图 / PDF 未配置 OSS 时抛出，禁止本地回退（双节点无共享磁盘）。
 *
 * @author Bookstore Dev
 * @since 2026-12-04
 */
public class DocStorageUnavailableException extends RuntimeException {

    public DocStorageUnavailableException(String message) {
        super(message);
    }
}
