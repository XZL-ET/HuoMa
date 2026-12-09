package com.bookstore.qrcode.config;

import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpServletResponseWrapper;

import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

/**
 * 将 {@link HttpServletResponse#getWriter()} 落到 {@link HttpServletResponse#getOutputStream()}。
 *
 * <p>Undertow 2.3.x 的 servlet Writer（{@code ServletPrintWriter}）在单次写入超过内部缓冲区且含
 * 多字节字符时会静默丢数据，表现为 Thymeleaf 大页面（如 {@code doc/fill} 约 38KB）在 ~32KB 处被截断；
 * 调大 buffer-size 只移动截断点、不根治，而 {@code getOutputStream()} 无此问题。经包装后，页面的字符
 * 由 JDK 的 {@link OutputStreamWriter} 正确编码为 UTF-8 字节再走输出流，从而完整写出。</p>
 */
public class ResponseWriterBridgeFilter implements Filter {

    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        if (!(response instanceof HttpServletResponse http) || response instanceof WriterBridgedResponse) {
            chain.doFilter(request, response);
            return;
        }
        WriterBridgedResponse wrapped = new WriterBridgedResponse(http);
        try {
            chain.doFilter(request, wrapped);
        } finally {
            wrapped.flushWriter();
        }
    }

    static final class WriterBridgedResponse extends HttpServletResponseWrapper {

        private PrintWriter writer;

        WriterBridgedResponse(HttpServletResponse response) {
            super(response);
        }

        @Override
        public PrintWriter getWriter() throws IOException {
            if (writer == null) {
                writer = new PrintWriter(new OutputStreamWriter(super.getOutputStream(), resolveCharset()), false);
            }
            return writer;
        }

        private Charset resolveCharset() {
            String encoding = getCharacterEncoding();
            // 容器默认的 ISO-8859-1 表示「未显式指定」，非真实意图；本应用模板统一为 UTF-8。
            boolean specified = encoding != null && !encoding.isBlank()
                && !"ISO-8859-1".equalsIgnoreCase(encoding.trim());
            if (specified) {
                try {
                    return Charset.forName(encoding);
                } catch (RuntimeException ignored) {
                    // 非法编码名回退到 UTF-8
                }
            }
            super.setCharacterEncoding(StandardCharsets.UTF_8.name());
            return StandardCharsets.UTF_8;
        }

        void flushWriter() {
            if (writer != null) {
                writer.flush();
            }
        }
    }
}
