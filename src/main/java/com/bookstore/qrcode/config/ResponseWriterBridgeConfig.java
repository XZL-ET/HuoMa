package com.bookstore.qrcode.config;

import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;

/**
 * 注册 {@link ResponseWriterBridgeFilter}，仅作用于家长端文书页面 {@code /doc/**}，
 * 修复 Undertow servlet Writer 对大页面多字节内容的截断。
 */
@Configuration
public class ResponseWriterBridgeConfig {

    @Bean
    public FilterRegistrationBean<ResponseWriterBridgeFilter> responseWriterBridgeFilter() {
        FilterRegistrationBean<ResponseWriterBridgeFilter> registration =
            new FilterRegistrationBean<>(new ResponseWriterBridgeFilter());
        registration.setName("responseWriterBridgeFilter");
        registration.addUrlPatterns("/doc/*");
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE);
        return registration;
    }
}
