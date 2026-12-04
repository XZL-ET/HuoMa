package com.bookstore.qrcode.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * FileStorageService 文书扩展存储测试（本地模式仅用于开发与测试）。
 *
 * @author Bookstore Dev
 * @since 2026-12-04
 */
@DisplayName("FileStorageService 文书扩展存储")
class FileStorageServiceDocTest {

    private final FileStorageService service = new FileStorageService();

    @TempDir
    Path tempDir;

    @Test
    void 本地模式可存生成文件并读回() throws Exception {
        ReflectionTestUtils.setField(service, "docPdfDir", tempDir.toString());
        var stored = service.storeGeneratedFile("%PDF-1.4".getBytes(), "doc-pdfs", "pdf");
        assertThat(stored.url()).startsWith("/uploads/doc-pdfs/");
        assertThat(service.readBytesByKey(stored.key())).isEqualTo("%PDF-1.4".getBytes());
    }

    @Test
    void 上传目录拒绝非文档扩展名() {
        var file = new MockMultipartFile("f", "x.exe", "application/octet-stream", new byte[]{1});
        assertThatThrownBy(() -> service.storeDocument(file, "doc-catalogs"))
            .hasMessageContaining("不支持");
    }
}
