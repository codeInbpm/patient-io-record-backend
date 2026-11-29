package com.patient.io.task;

import com.patient.io.service.AlertCenterService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 告警自动关闭。
 *
 * 责任护士上报「已处理」后，护士长小程序端复核前有一个观察窗口（默认 6 小时，可配 alert.auto-close-hours）。
 * 窗口内没人复核就自动关闭，关闭方式记 AUTO；护士长主动复核关闭记 REVIEW，
 * 两者在列表上分开显示，便于事后判断是「真的核过」还是「超时放行」。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AlertAutoCloseTask {

    private final AlertCenterService alertCenterService;

    /** 每 10 分钟扫一次，6 小时的窗口不需要秒级精度 */
    @Scheduled(cron = "0 */10 * * * ?")
    public void autoCloseResolved() {
        try {
            alertCenterService.autoCloseExpired();
        } catch (Exception e) {
            log.error("告警自动关闭任务执行失败: {}", e.getMessage(), e);
        }
    }
}
