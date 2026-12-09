package com.bookstore.qrcode.job;

import com.bookstore.qrcode.service.AlertService;
import com.bookstore.qrcode.service.RegionWelcomeConfigService;
import com.bookstore.qrcode.service.ScheduledJobGuard;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * 地区欢迎语小程序卡封面/视频素材每日保温任务。
 *
 * <p>企微临时素材有效期为 3 天，过期后小程序卡与欢迎视频将无法发送。本任务每天凌晨重传
 * 超过 2 天的封面与视频素材，把有效期续上；任一配置行重传失败时，合并为一条系统级告警。</p>
 *
 * <p>生产为双节点 active-active，{@code @Scheduled} 在两台上各自触发，故经
 * {@link ScheduledJobGuard#runExclusive} 加 Redis 锁，保证同一时刻只有一台执行。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class RegionWelcomeMediaWarmJob {

    private static final String LOCK_KEY = "job:region-media-warm";
    private static final Duration LOCK_TTL = Duration.ofMinutes(10);

    private final RegionWelcomeConfigService regionWelcomeConfigService;
    private final AlertService alertService;
    private final ScheduledJobGuard jobGuard;

    /** 每日 03:25 执行素材保温。 */
    @Scheduled(cron = "0 25 3 * * *")
    public void warm() {
        jobGuard.runExclusive(LOCK_KEY, LOCK_TTL, this::doWarm);
    }

    void doWarm() {
        int failed;
        try {
            failed = regionWelcomeConfigService.warmExpiredMedia();
        } catch (Exception e) {
            log.error("地区欢迎语素材保温任务失败", e);
            return;
        }
        if (failed > 0) {
            alertService.alertRegionMediaWarmFailed(failed);
        } else {
            alertService.resolveOpenByType("region_media_warm_fail");
        }
    }
}
