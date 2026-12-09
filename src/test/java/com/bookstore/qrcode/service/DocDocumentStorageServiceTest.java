package com.bookstore.qrcode.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

/**
 * DocDocumentStorageService OSS 强约束测试：未启用 OSS 时禁止本地回退。
 *
 * @author Bookstore Dev
 * @since 2026-12-04
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("DocDocumentStorageService OSS 强约束")
class DocDocumentStorageServiceTest {

    @Mock FileStorageService fileStorage;
    @InjectMocks DocDocumentStorageService service;

    @Test
    void OSS未启用时拒绝存签字图() {
        when(fileStorage.ossEnabled()).thenReturn(false);
        assertThatThrownBy(() -> service.storeSignature(new byte[]{1}))
            .isInstanceOf(DocStorageUnavailableException.class)
            .hasMessageContaining("OSS");
    }

    @Test
    void OSS未启用时可用性预检抛异常() {
        when(fileStorage.ossEnabled()).thenReturn(false);
        assertThatThrownBy(() -> service.ensureAvailable())
            .isInstanceOf(DocStorageUnavailableException.class)
            .hasMessageContaining("OSS");
    }

    @Test
    void OSS启用时可用性预检通过() {
        when(fileStorage.ossEnabled()).thenReturn(true);
        service.ensureAvailable();
    }

    @Test
    void OSS启用时按目录存储() {
        when(fileStorage.ossEnabled()).thenReturn(true);
        when(fileStorage.storeGeneratedFile(any(), eq("doc-signatures"), eq("png")))
            .thenReturn(new FileStorageService.StoredFile("https://x/s.png", "doc-signatures/s.png"));
        assertThat(service.storeSignature(new byte[]{1}).key()).isEqualTo("doc-signatures/s.png");
    }

    @Test
    void 空签字图在边界即被拒绝() {
        assertThatThrownBy(() -> service.storeSignature(null))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("签字图");
        assertThatThrownBy(() -> service.storeSignature(new byte[0]))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("签字图");
    }

    @Test
    void 空归档PDF在边界即被拒绝() {
        assertThatThrownBy(() -> service.storePdf(null))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("PDF");
        assertThatThrownBy(() -> service.storePdf(new byte[0]))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("PDF");
    }

    @Test
    void 空目录PDF在边界即被拒绝() {
        assertThatThrownBy(() -> service.storeCatalog((byte[]) null))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("目录文件");
        assertThatThrownBy(() -> service.storeCatalog(new byte[0]))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("目录文件");
    }

    @Test
    void 空目录图片在边界即被拒绝() {
        assertThatThrownBy(() -> service.storeCatalogImage(null, "png"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("目录图片");
    }

    @Test
    void 目录图片扩展名白名单() {
        assertThatThrownBy(() -> service.storeCatalogImage(new byte[]{1}, "gif"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("格式");
    }

    @Test
    void 目录PDF委托生成文件存储() {
        when(fileStorage.ossEnabled()).thenReturn(true);
        when(fileStorage.storeGeneratedFile(any(), eq("doc-catalogs"), eq("pdf")))
            .thenReturn(new FileStorageService.StoredFile("https://x/c.pdf", "doc-catalogs/c.pdf"));
        assertThat(service.storeCatalog(new byte[]{1}).key()).isEqualTo("doc-catalogs/c.pdf");
    }

    @Test
    void 目录图片按原扩展名委托() {
        when(fileStorage.ossEnabled()).thenReturn(true);
        when(fileStorage.storeGeneratedFile(any(), eq("doc-catalogs"), eq("jpg")))
            .thenReturn(new FileStorageService.StoredFile("https://x/p.jpg", "doc-catalogs/p.jpg"));
        assertThat(service.storeCatalogImage(new byte[]{1}, "JPG").key()).isEqualTo("doc-catalogs/p.jpg");
    }

    @Test
    void OSS未启用时拒绝存目录图片() {
        when(fileStorage.ossEnabled()).thenReturn(false);
        assertThatThrownBy(() -> service.storeCatalogImage(new byte[]{1}, "png"))
            .isInstanceOf(DocStorageUnavailableException.class)
            .hasMessageContaining("OSS");
    }
}
