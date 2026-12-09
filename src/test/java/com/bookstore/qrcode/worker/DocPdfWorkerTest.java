package com.bookstore.qrcode.worker;

import com.bookstore.qrcode.config.RedisConfig;
import com.bookstore.qrcode.entity.DocSubmission;
import com.bookstore.qrcode.repository.DocSubmissionRepository;
import com.bookstore.qrcode.service.DocPdfGenerationService;
import com.bookstore.qrcode.service.MessageGuardService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StreamOperations;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@DisplayName("文书 PDF 异步生成 Worker")
class DocPdfWorkerTest {

    private StreamOperations<String, Object, Object> streamOps;
    private DocSubmissionRepository submissionRepo;
    private DocPdfGenerationService generationService;
    private MessageGuardService messageGuardService;
    private DocPdfWorker worker;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        streamOps = mock(StreamOperations.class);
        when(redisTemplate.opsForStream()).thenReturn(streamOps);
        submissionRepo = mock(DocSubmissionRepository.class);
        generationService = mock(DocPdfGenerationService.class);
        messageGuardService = mock(MessageGuardService.class);
        worker = new DocPdfWorker(redisTemplate, submissionRepo, generationService, messageGuardService);
    }

    private static DocSubmission submission(Long id) {
        return DocSubmission.builder().id(id).viewToken("tok").voided(false).build();
    }

    private void verifyAcked(String msgId) {
        verify(streamOps).acknowledge(
            RedisConfig.DOCPDF_STREAM_KEY, RedisConfig.DOCPDF_CONSUMER_GROUP, msgId);
    }

    @Test
    @DisplayName("待生成提交渲染并 ACK")
    void 待生成提交渲染并ACK() {
        DocSubmission s = submission(100L);
        when(submissionRepo.findById(100L)).thenReturn(Optional.of(s));

        worker.handleMessage("doc-pdf-worker-1", "1-0", Map.of("submission_id", "100"));

        verify(generationService).generateAndStore(s);
        verifyAcked("1-0");
        verify(messageGuardService, never())
            .markRetryOrDead(anyString(), anyString(), anyString(), anyMap(), any());
    }

    @Test
    @DisplayName("成稿已存在时跳过渲染（幂等）")
    void 已有成稿跳过渲染() {
        DocSubmission s = submission(101L);
        s.setPdfKey("doc-pdfs/existing.pdf");
        when(submissionRepo.findById(101L)).thenReturn(Optional.of(s));

        worker.handleMessage("doc-pdf-worker-1", "1-1", Map.of("submission_id", "101"));

        verify(generationService, never()).generateAndStore(any());
        verifyAcked("1-1");
    }

    @Test
    @DisplayName("已作废提交跳过渲染")
    void 已作废跳过渲染() {
        DocSubmission s = submission(102L);
        s.setVoided(true);
        when(submissionRepo.findById(102L)).thenReturn(Optional.of(s));

        worker.handleMessage("doc-pdf-worker-1", "1-2", Map.of("submission_id", "102"));

        verify(generationService, never()).generateAndStore(any());
        verifyAcked("1-2");
    }

    @Test
    @DisplayName("提交不存在时 ACK 不重试")
    void 提交不存在直接ACK() {
        when(submissionRepo.findById(103L)).thenReturn(Optional.empty());

        worker.handleMessage("doc-pdf-worker-1", "1-3", Map.of("submission_id", "103"));

        verify(generationService, never()).generateAndStore(any());
        verifyAcked("1-3");
        verify(messageGuardService, never())
            .markRetryOrDead(anyString(), anyString(), anyString(), anyMap(), any());
    }

    @Test
    @DisplayName("渲染失败交给重试守护，不自行 ACK")
    void 渲染失败走重试() {
        DocSubmission s = submission(104L);
        when(submissionRepo.findById(104L)).thenReturn(Optional.of(s));
        doThrow(new IllegalStateException("渲染失败")).when(generationService).generateAndStore(s);

        worker.handleMessage("doc-pdf-worker-1", "1-4", Map.of("submission_id", "104"));

        verify(messageGuardService).markRetryOrDead(
            eq(RedisConfig.DOCPDF_STREAM_KEY), eq(RedisConfig.DOCPDF_CONSUMER_GROUP),
            eq("1-4"), eq(Map.of("submission_id", "104")), contains("渲染失败"));
        verify(streamOps, never()).acknowledge(anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("退避未到期的消息留在 PEL 不处理")
    void 退避未到期不处理() {
        String retryAt = String.valueOf(Instant.now().getEpochSecond() + 120);

        worker.handleMessage("doc-pdf-worker-1", "1-5",
            Map.of("submission_id", "105", "_retry_at", retryAt));

        verify(submissionRepo, never()).findById(any());
        verify(streamOps, never()).acknowledge(anyString(), anyString(), anyString());
        verify(messageGuardService, never())
            .markRetryOrDead(anyString(), anyString(), anyString(), anyMap(), any());
    }

    @Test
    @DisplayName("缺少提交 ID 的消息直接 ACK 防 PEL 泄漏")
    void 缺少提交ID直接ACK() {
        worker.handleMessage("doc-pdf-worker-1", "1-6", Map.of());

        verify(generationService, never()).generateAndStore(any());
        verifyAcked("1-6");
    }

    @Test
    @DisplayName("被 Spring 包装在 cause 里的 NOGROUP 也能识别")
    void 包装异常里的NOGROUP可识别() {
        // RedisSystemException 的 message 是「Error in execution」，NOGROUP 只在 cause 里
        RuntimeException wrapped = new RuntimeException("Error in execution",
            new IllegalStateException("NOGROUP No such key 'doc:pdf:stream'"));

        assertThat(DocPdfWorker.isNoGroup(wrapped)).isTrue();
        assertThat(DocPdfWorker.isNoGroup(new RuntimeException("boom"))).isFalse();
    }
}
