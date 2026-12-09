package com.bookstore.qrcode.worker;

import com.bookstore.qrcode.config.RedisConfig;
import com.bookstore.qrcode.entity.DocSubmission;
import com.bookstore.qrcode.repository.DocSubmissionRepository;
import com.bookstore.qrcode.service.DocPdfGenerationService;
import com.bookstore.qrcode.service.MessageGuardService;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.connection.stream.Consumer;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.ReadOffset;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.connection.stream.StreamOffset;
import org.springframework.data.redis.connection.stream.StreamReadOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;

/**
 * Redis Stream 消费者 —— 异步生成文书成稿 PDF。
 *
 * <p>提交链路在签名图存档后向 {@code doc:pdf:stream} 投递 {@code submission_id}，
 * 本 Worker 从提交行中已存档的模板/字段/地区变量快照重建 PDF 并回填 {@code pdfUrl/pdfKey}。
 * 与 TagWorker 同一套消费组语义：处理成功 ACK，失败交给
 * {@link MessageGuardService#markRetryOrDead} 做指数退避重试与死信兜底。</p>
 *
 * <p>幂等：已作废、已生成（{@code pdfKey} 非空）或已不存在的提交直接 ACK。
 * 进程崩溃导致消息丢失时，由 {@link DocPdfSweepWorker} 按数据库滞留行补投。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DocPdfWorker {

    private final StringRedisTemplate redisTemplate;
    private final DocSubmissionRepository submissionRepo;
    private final DocPdfGenerationService pdfGenerationService;
    private final MessageGuardService messageGuardService;

    @Autowired
    @Qualifier("taskExecutor")
    private Executor taskExecutor;

    private volatile boolean running = true;
    @Value("${app.worker.docpdf.threads:2}")
    private int consumerThreads;
    private static final String CONSUMER_PREFIX = "doc-pdf-worker";

    @PostConstruct
    public void start() {
        for (int i = 1; i <= consumerThreads; i++) {
            final int threadId = i;
            final String consumerName = RedisConfig.consumerName(CONSUMER_PREFIX, threadId);
            taskExecutor.execute(() -> consumeLoop(consumerName, threadId));
        }
        log.info("DocPdfWorker 已启动 {} 个消费线程, Stream={}, Group={}",
            consumerThreads, RedisConfig.DOCPDF_STREAM_KEY, RedisConfig.DOCPDF_CONSUMER_GROUP);
    }

    @PreDestroy
    public void shutdown() {
        running = false;
    }

    private void consumeLoop(String consumerName, int threadId) {
        while (running) {
            try {
                List<MapRecord<String, Object, Object>> records = redisTemplate.opsForStream()
                    .read(
                        Consumer.from(RedisConfig.DOCPDF_CONSUMER_GROUP, consumerName),
                        StreamReadOptions.empty().count(25).block(Duration.ofSeconds(5)),
                        StreamOffset.create(RedisConfig.DOCPDF_STREAM_KEY, ReadOffset.lastConsumed())
                    );

                if (records == null || records.isEmpty()) {
                    Thread.sleep(100);
                    continue;
                }

                for (MapRecord<String, Object, Object> record : records) {
                    handleMessage(consumerName, record.getId().getValue(), record.getValue());
                }

                try {
                    redisTemplate.opsForStream().trim(
                        RedisConfig.DOCPDF_STREAM_KEY, RedisConfig.DOCPDF_STREAM_MAXLEN, true);
                } catch (Exception e) {
                    log.debug("DOCPDF_STREAM trim 跳过: {}", e.getMessage());
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            } catch (Exception e) {
                if (isNoGroup(e)) {
                    createGroupIfMissing();
                    continue;
                }
                log.error("DocPdfWorker-{} 消费异常, 5s 后重试", threadId, e);
                try {
                    Thread.sleep(5000);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        log.warn("DocPdfWorker-{} 已停止", threadId);
    }

    /**
     * 处理单条消息：成功即 ACK；失败交给重试守护（其内部负责 ACK）。
     * 退避未到期的消息不 ACK，留在 PEL 由 PEL 回收机制按到期时间重投。
     */
    void handleMessage(String consumerName, String msgId, Map<Object, Object> value) {
        String retryAt = value.get("_retry_at") == null ? null : String.valueOf(value.get("_retry_at"));
        if (retryAt != null) {
            try {
                if (Long.parseLong(retryAt) > Instant.now().getEpochSecond()) {
                    return;
                }
            } catch (NumberFormatException ignored) {
            }
        }

        Object rawId = value.get("submission_id");
        String submissionId = rawId == null ? null : String.valueOf(rawId);
        Map<String, String> fields = new LinkedHashMap<>();
        if (submissionId != null) {
            fields.put("submission_id", submissionId);
        }

        try {
            processSubmission(submissionId);
            redisTemplate.opsForStream().acknowledge(
                RedisConfig.DOCPDF_STREAM_KEY, RedisConfig.DOCPDF_CONSUMER_GROUP, msgId);
        } catch (Exception e) {
            log.error("文书 PDF 异步生成失败: consumer={}, msgId={}, submission={}",
                consumerName, msgId, submissionId, e);
            if (fields.isEmpty()) {
                // 无业务键无法重试，ACK 掉防 PEL 泄漏
                redisTemplate.opsForStream().acknowledge(
                    RedisConfig.DOCPDF_STREAM_KEY, RedisConfig.DOCPDF_CONSUMER_GROUP, msgId);
                return;
            }
            messageGuardService.markRetryOrDead(RedisConfig.DOCPDF_STREAM_KEY,
                RedisConfig.DOCPDF_CONSUMER_GROUP, msgId, fields, e.getMessage());
        }
    }

    void processSubmission(String submissionId) {
        if (submissionId == null || submissionId.isBlank()) {
            log.warn("文书 PDF 任务缺少 submission_id，跳过");
            return;
        }
        Long id;
        try {
            id = Long.valueOf(submissionId.trim());
        } catch (NumberFormatException e) {
            log.warn("文书 PDF 任务 submission_id 非法: {}", submissionId);
            return;
        }
        DocSubmission submission = submissionRepo.findById(id).orElse(null);
        if (submission == null) {
            log.warn("文书 PDF 任务对应提交不存在: id={}", id);
            return;
        }
        if (Boolean.TRUE.equals(submission.getVoided())) {
            log.info("文书 PDF 任务对应提交已作废，跳过: id={}", id);
            return;
        }
        if (submission.getPdfKey() != null && !submission.getPdfKey().isBlank()) {
            return;
        }
        pdfGenerationService.generateAndStore(submission);
        log.info("文书 PDF 异步生成完成: submission={}", id);
    }

    /**
     * Spring Data Redis 把 NOGROUP 包在 {@code RedisSystemException} 的 cause 里，
     * 外层 message 只有「Error in execution」，必须沿 cause 链判断。
     */
    static boolean isNoGroup(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t.getMessage() != null && t.getMessage().contains("NOGROUP")) {
                return true;
            }
        }
        return false;
    }

    private void createGroupIfMissing() {
        try {
            RecordId initId = redisTemplate.opsForStream()
                .add(RedisConfig.DOCPDF_STREAM_KEY, Map.of("_init", "1"));
            redisTemplate.opsForStream().createGroup(RedisConfig.DOCPDF_STREAM_KEY,
                ReadOffset.from("0-0"), RedisConfig.DOCPDF_CONSUMER_GROUP);
            redisTemplate.opsForStream().delete(RedisConfig.DOCPDF_STREAM_KEY, initId);
        } catch (Exception e) {
            log.warn("DocPdfWorker Stream/ConsumerGroup 创建异常: {}", e.getMessage());
        }
    }
}
