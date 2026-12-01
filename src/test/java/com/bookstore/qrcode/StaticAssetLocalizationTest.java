package com.bookstore.qrcode;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 守卫测试：前端静态资源必须本地化，不得依赖公网 CDN。
 * <p>公网 CDN（jsdelivr/unpkg/bootcdn）在部分网络下会长时间阻塞甚至不可达，
 * 导致后台页面渲染卡死。所有页面引用的库都应随应用一起打包。</p>
 */
class StaticAssetLocalizationTest {

    private static final List<String> FORBIDDEN_HOSTS =
            List.of("cdn.jsdelivr.net", "unpkg.com", "cdn.bootcdn.net");

    private static final List<String> VENDORED_ASSETS = List.of(
            "static/vendor/bootstrap/bootstrap.min.css",
            "static/vendor/bootstrap/bootstrap.bundle.min.js",
            "static/vendor/bootstrap-icons/bootstrap-icons.min.css",
            "static/vendor/bootstrap-icons/fonts/bootstrap-icons.woff2",
            "static/vendor/bootstrap-icons/fonts/bootstrap-icons.woff",
            "static/vendor/htmx/htmx.min.js",
            "static/vendor/chartjs/chart.umd.js",
            "static/vendor/pinyin-pro/pinyin-pro.index.js");

    @Test
    void templatesDoNotReferenceExternalCdnHosts() throws IOException {
        List<String> offenders = new ArrayList<>();
        try (Stream<Path> files = Files.walk(Path.of("src/main/resources/templates"))) {
            files.filter(p -> p.toString().endsWith(".html")).forEach(p -> {
                String text;
                try {
                    text = Files.readString(p);
                } catch (IOException e) {
                    throw new RuntimeException(e);
                }
                for (String host : FORBIDDEN_HOSTS) {
                    if (text.contains(host)) {
                        offenders.add(p + " -> " + host);
                    }
                }
            });
        }
        assertEquals(List.of(), offenders, "模板仍引用公网 CDN：" + offenders);
    }

    @Test
    void vendoredAssetsExistOnClasspath() {
        for (String asset : VENDORED_ASSETS) {
            assertTrue(new ClassPathResource(asset).exists(), "缺少本地静态资源: " + asset);
        }
    }
}
