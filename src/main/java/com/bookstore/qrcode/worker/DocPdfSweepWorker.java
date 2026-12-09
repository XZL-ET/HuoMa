package com.bookstore.qrcode.worker;

import com.bookstore.qrcode.config.RedisConfig;
import com.bookstore.qrcode.entity.AgentAlert;
import com.bookstore.qrcode.entity.DocSubmission;
import com.bookstore.qrcode.repository.DocSubmissionRepository;
import com.bookstore.qrcode.service.AlertService;
import com.bookstore.qrcode.service.ScheduledJobGuard;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 文书 PDF 异步生成的兜底补偿。
 *
 * <p><b>为什么需要：</b>提交链路先落库再入队，两步之间存在崩溃窗口 ——
 * 落库成功、XADD 之前进程被杀，消息就永远不在 Stream 里，成稿页会一直停在
 * 「存档文件生成中」。同理，入队后 Redis 主从切换丢消息、Stream trim 砍掉
 * 未消费消息，也需要一条数据库驱动的补偿路径。</p>
 *
 * <p>每轮扫描超过宽限期（默认 120s，给正常异步生成留足时间）仍无 {@code pdfKey}
 * 的有效提交，重新 XADD 入队。单条累计补偿超过 {@value #MAX_SWEEP_ATTEMPTS} 次
 * 仍未成功时停止自动补偿并告警 —— 持续失败通常是确定性错误，靠重投无法自愈。
 * 双机 active-active 下用 {@link ScheduledJobGuard} 互斥，避免两边同时补投。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DocPdfSweepWorker {

    private final DocSubmissionRepository submissionRepo;
    private final StringRedisTemplate redisTemplate;
    private final ScheduledJobGuard jobGuard;
    private final AlertService alertService;

    static final String LOCK_KEY = "lock:job:docpdf-sweep";
    static final Duration LOCK_TTL = Duration.ofMinutes(4);
    static final String ATTEMPT_KEY_PREFIX = "docpdf:sweep:attempt:";
    static final String ALERT_THROTTLE_KEY = "throttle:alert:docpdf_sweep_exhausted";
    static final int MAX_SWEEP_ATTEMPTS = 6;

    @Value("${app.worker.docpdf.sweep-grace-seconds:120}")
    private long graceSeconds;

    @Scheduled(fixedDelayString = "${app.worker.docpdf.sweep-ms:300000}",
               initialDelayString = "${app.worker.docpdf.sweep-initial-delay-ms:60000}")
    public void sweep() {
        jobGuard.runExclusive(LOCK_KEY, LOCK_TTL, this::sweepPending);
    }

    void sweepPending() {
        LocalDateTime cutoff = LocalDateTime.now().minusSeconds(graceSeconds);
        List<DocSubmission> pending = submissionRepo
            .findTop50ByPdfKeyIsNullAndVoidedFalseAndSubmittedAtBeforeOrderBySubmittedAtAsc(cutoff);
        if (pending == null || pending.isEmpty()) {
            alertService.resolveOpenByType("docpdf_sweep_exhausted");
            return;
        }

        int requeued = 0;
        boolean failed = false;
        List<Long> exhaustedIds = new ArrayList<>();
        for (DocSubmission submission : pending) {
            Requeue result = requeue(submission.getId());
            switch (result) {
                case REQUEUED -> requeued++;
                case EXHAUSTED -> exhaustedIds.add(submission.getId());
                case FAILED -> failed = true;
            }
        }

        if (requeued > 0) {
            log.info("文书 PDF 兜底补偿: 重新入队 {} 条", requeued);
        }
        if (!exhaustedIds.isEmpty()) {
            log.warn("文书 PDF 补偿 {} 次仍无成稿: ids={}", MAX_SWEEP_ATTEMPTS, exhaustedIds);
            alertExhausted(exhaustedIds);
        } else if (!failed) {
            alertService.resolveOpenByType("docpdf_sweep_exhausted");
        }
    }

    private void alertExhausted(List<Long> ids) {
        if (!jobGuard.firstWithin(ALERT_THROTTLE_KEY, Duration.ofHours(1))) {
            return;
        }
        alertService.createAlert(null, "docpdf_sweep_exhausted",
            AgentAlert.AlertSeverity.high,
            String.format("文书 PDF 已补偿 %d 次仍无成稿，停止自动补偿，需人工排查: submissionIds=%s",
                MAX_SWEEP_ATTEMPTS, ids),
            AgentAlert.AutoAction.none, null);
    }

    private Requeue requeue(Long submissionId) {
        String attemptKey = ATTEMPT_KEY_PREFIX + submissionId;
        Long attempts;
        try {
            attempts = redisTemplate.opsForValue().increment(attemptKey);
            redisTemplate.expire(attemptKey, Duration.ofDays(1));
        } catch (RuntimeException e) {
            log.warn("文书 PDF 补偿计数失败，跳过: submission={}", submissionId, e);
            return Requeue.FAILED;
        }
        if (attempts != null && attempts > MAX_SWEEP_ATTEMPTS) {
            return Requeue.EXHAUSTED;
        }
        try {
            redisTemplate.opsForStream().add(RedisConfig.DOCPDF_STREAM_KEY,
                Map.of("submission_id", String.valueOf(submissionId)));
            return Requeue.REQUEUED;
        } catch (RuntimeException e) {
            log.warn("文书 PDF 补偿入队失败: submission={}", submissionId, e);
            return Requeue.FAILED;
        }
    }

    enum Requeue {
        REQUEUED,
        EXHAUSTED,
        FAILED
    }
}
