package com.bookstore.qrcode.config;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.stereotype.Controller;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.servlet.mvc.support.RedirectAttributesModelMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 覆盖 {@link GlobalControllerAdvice} 对超过 servlet multipart 上限请求的处理：
 * 地区文书页重定向并提示，其它上传路径维持原有异常语义。
 *
 * <p>真实的 {@link MaxUploadSizeExceededException} 在请求解析阶段抛出（尚未定位到控制器，
 * handler 为 null）；这里用会抛出同类型异常的桩控制器验证 advice 的分支与跳转，
 * 并通过直接调用验证非地区文书路径不吞异常。</p>
 */
class GlobalControllerAdviceUploadTest {

    @Controller
    static class ThrowingUploadController {
        @PostMapping("/admin/doc-regions/{id}/upload-variable")
        public String docRegionUpload() {
            throw new MaxUploadSizeExceededException(21L * 1024 * 1024);
        }
    }

    @Test
    void 地区文书页超过multipart上限被重定向并提示() throws Exception {
        MockMvc mockMvc = MockMvcBuilders.standaloneSetup(new ThrowingUploadController())
            .setControllerAdvice(new GlobalControllerAdvice())
            .build();

        mockMvc.perform(post("/admin/doc-regions/7/upload-variable"))
            .andExpect(status().is3xxRedirection())
            .andExpect(redirectedUrl("/admin/doc-regions"))
            .andExpect(flash().attributeExists("error"))
            .andExpect(flash().attribute("error", containsString("20MB")));
    }

    @Test
    void 其它上传路径保持原有异常语义() {
        GlobalControllerAdvice advice = new GlobalControllerAdvice();
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/admin/form-templates/upload");
        RedirectAttributesModelMap ra = new RedirectAttributesModelMap();
        MaxUploadSizeExceededException ex = new MaxUploadSizeExceededException(21L * 1024 * 1024);

        assertThatThrownBy(() -> advice.handleMaxUploadSize(ex, request, ra)).isSameAs(ex);
        assertThat(ra.getFlashAttributes()).isEmpty();
    }
}
