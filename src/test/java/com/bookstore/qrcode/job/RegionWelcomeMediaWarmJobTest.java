package com.bookstore.qrcode.job;

import com.bookstore.qrcode.service.AlertService;
import com.bookstore.qrcode.service.RegionWelcomeConfigService;
import com.bookstore.qrcode.service.ScheduledJobGuard;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@DisplayName("地区欢迎语素材保温定时任务")
@ExtendWith(MockitoExtension.class)
class RegionWelcomeMediaWarmJobTest {

    @Mock
    ScheduledJobGuard guard;
    @Mock
    RegionWelcomeConfigService service;
    @Mock
    AlertService alertService;

    @InjectMocks
    RegionWelcomeMediaWarmJob job;

    @Test
    @DisplayName("有行重传失败时合并告警一次")
    void alertsOnceWhenSomeRowsFail() {
        when(guard.runExclusive(anyString(), any(), any())).thenAnswer(inv -> {
            ((Runnable) inv.getArgument(2)).run();
            return true;
        });
        when(service.warmExpiredMedia()).thenReturn(2);
        job.warm();
        verify(alertService).alertRegionMediaWarmFailed(2);
    }

    @Test
    @DisplayName("无失败行时自动关闭保温告警且不新开告警")
    void noAlertWhenNothingFailed() {
        when(guard.runExclusive(anyString(), any(), any())).thenAnswer(inv -> {
            ((Runnable) inv.getArgument(2)).run();
            return true;
        });
        when(service.warmExpiredMedia()).thenReturn(0);
        job.warm();
        verify(alertService).resolveOpenByType("region_media_warm_fail");
        verify(alertService, never()).alertRegionMediaWarmFailed(anyInt());
    }

    @Test
    @DisplayName("锁被占用时跳过，不调用服务与告警")
    void skipsWhenLockBusy() {
        when(guard.runExclusive(anyString(), any(), any())).thenReturn(false);
        job.warm();
        verifyNoInteractions(service, alertService);
    }

    @Test
    @DisplayName("仓储查询失败不逃逸，定时任务不崩溃且不告警")
    void repositoryFailureDoesNotEscape() {
        when(guard.runExclusive(anyString(), any(), any())).thenAnswer(inv -> {
            ((Runnable) inv.getArgument(2)).run();
            return true;
        });
        when(service.warmExpiredMedia()).thenThrow(new RuntimeException("db down"));
        assertDoesNotThrow(job::warm);
        verifyNoInteractions(alertService);
    }

    @Test
    @DisplayName("按约定的锁键与 TTL 获取分布式锁")
    void usesExpectedLockKeyAndTtl() {
        when(guard.runExclusive(anyString(), any(), any())).thenAnswer(inv -> {
            ((Runnable) inv.getArgument(2)).run();
            return true;
        });
        when(service.warmExpiredMedia()).thenReturn(0);
        job.warm();
        verify(guard).runExclusive(eq("job:region-media-warm"), eq(Duration.ofMinutes(10)), any());
    }
}
