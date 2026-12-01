package com.bookstore.qrcode.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("FileStorageService 存储键 API")
class FileStorageServiceKeyTest {

    private final FileStorageService service = new FileStorageService();

    @TempDir
    Path tempDir;

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(service, "mpCoverDir", tempDir.toString());
    }

    @Test
    void storeReadDeleteByKeyRoundTrips() throws Exception {
        var file = new MockMultipartFile("f", "a.jpg", "image/jpeg", "hello".getBytes());
        var stored = service.storeWithKey(file, "mp-covers");
        assertTrue(stored.key().startsWith("mp-covers/"));
        assertArrayEquals("hello".getBytes(), service.readBytesByKey(stored.key()));
        service.deleteByKey(stored.key());
        assertNull(service.readBytesByKey(stored.key()));
    }

    @Test
    void storeStillWritesUnderMpCoversDir() {
        var file = new MockMultipartFile("f", "b.png", "image/png", "x".getBytes());
        String url = service.store(file, "mp-covers");
        assertTrue(url.startsWith("/uploads/mp-covers/"));
        String filename = url.substring(url.lastIndexOf('/') + 1);
        assertTrue(Files.exists(tempDir.resolve(filename)));
    }
}
