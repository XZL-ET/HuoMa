package com.bookstore.qrcode.worker;

import com.bookstore.qrcode.config.RedisConfig;
import com.bookstore.qrcode.entity.DocSubmission;
import com.bookstore.qrcode.repository.DocSubmissionRepository;
import com.bookstore.qrcode.service.AlertService;
import com.bookstore.qrcode.service.ScheduledJobGuard;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StreamOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@DisplayName("文书 PDF 兜底补偿扫描")
class DocPdfSweepWorkerTest {

    private DocSubmissionRepository submissionRepo;
    private ValueOperations<String, String> valueOps;
    private StreamOperations<String, Object, Object> streamOps;
    private ScheduledJobGuard jobGuard;
    private AlertService alertService;
    private DocPdfSweepWorker worker;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        submissionRepo = mock(DocSubmissionRepository.class);
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        valueOps = mock(ValueOperations.class);
        streamOps = mock(StreamOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOps);
        when(redisTemplate.opsForStream()).thenReturn(streamOps);
        jobGuard = mock(ScheduledJobGuard.class);
        when(jobGuard.runExclusive(anyString(), any(Duration.class), any(Runnable.class)))
            .thenAnswer(inv -> {
                inv.getArgument(2, Runnable.class).run();
                return true;
            });
        when(jobGuard.firstWithin(anyString(), any(Duration.class))).thenReturn(true);
        alertService = mock(AlertService.class);
        worker = new DocPdfSweepWorker(submissionRepo, redisTemplate, jobGuard, alertService);
        ReflectionTestUtils.setField(worker, "graceSeconds", 120L);
    }

    private static DocSubmission pending(Long id) {
        return DocSubmission.builder().id(id).viewToken("tok-" + id)
            .voided(false).submittedAt(LocalDateTime.now().minusMinutes(10)).build();
    }

    @Test
    @DisplayName("滞留提交重新入队")
    void 滞留提交重新入队() {
        when(submissionRepo
            .findTop50ByPdfKeyIsNullAndVoidedFalseAndSubmittedAtBeforeOrderBySubmittedAtAsc(any()))
            .thenReturn(List.of(pending(1L), pending(2L)));
        when(valueOps.increment(anyString())).thenReturn(1L, 2L);

        worker.sweep();

        verify(streamOps).add(RedisConfig.DOCPDF_STREAM_KEY, Map.of("submission_id", "1"));
        verify(streamOps).add(RedisConfig.DOCPDF_STREAM_KEY, Map.of("submission_id", "2"));
        verify(alertService, never()).createAlert(any(), any(), any(), any(), any(), any());
    }

    @Test
    @DisplayName("超过补偿上限不再入队并告警")
    void 超过上限不再入队并告警() {
        when(submissionRepo
            .findTop50ByPdfKeyIsNullAndVoidedFalseAndSubmittedAtBeforeOrderBySubmittedAtAsc(any()))
            .thenReturn(List.of(pending(7L)));
        when(valueOps.increment(anyString())).thenReturn(7L);

        worker.sweep();

        verify(streamOps, never()).add(anyString(), anyMap());
        verify(alertService).createAlert(any(), any(), any(), any(), any(), any());
    }

    @Test
    @DisplayName("无滞留提交时不入队不告警")
    void 无滞留提交时不动作() {
        when(submissionRepo
            .findTop50ByPdfKeyIsNullAndVoidedFalseAndSubmittedAtBeforeOrderBySubmittedAtAsc(any()))
            .thenReturn(List.of());

        worker.sweep();

        verify(streamOps, never()).add(anyString(), anyMap());
        verify(alertService, never()).createAlert(any(), any(), any(), any(), any(), any());
    }
}
