package com.bookstore.qrcode.controller;

import com.bookstore.qrcode.dto.DocSubmitRequest;
import com.bookstore.qrcode.service.DocSubmissionService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 家长端文书接口。
 *
 * <p>当前仅实现提交接口；填写页与成稿页由后续任务补充。提交时校验与存档逻辑全部下沉到
 * {@link DocSubmissionService}，本控制器只负责 JSON 入参/出参与异常兜底。</p>
 *
 * @author Bookstore Dev
 * @since 2026-12-04
 */
@Slf4j
@RestController
@RequestMapping("/api/doc")
@RequiredArgsConstructor
public class DocController {

    private final DocSubmissionService submissionService;

    /** 提交文书：返回 {@code {success, error, documentUrl}}；异常兜底为成功=false。 */
    @PostMapping("/submit")
    public Map<String, Object> submit(@RequestBody DocSubmitRequest request) {
        Map<String, Object> result = new LinkedHashMap<>();
        try {
            DocSubmissionService.DocSubmitResult submitted = submissionService.submit(request);
            result.put("success", submitted.success());
            result.put("error", submitted.error());
            result.put("documentUrl", submitted.documentUrl());
        } catch (Exception e) {
            log.error("文书提交异常", e);
            result.put("success", false);
            result.put("error", "提交失败，请稍后重试");
            result.put("documentUrl", null);
        }
        return result;
    }
}
