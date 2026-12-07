package com.patient.io.task;

import com.patient.io.service.BedTransferService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 预约调床/转科到期自动生效任务（每30秒扫描一次）。
 */
@Slf4j
@Component
public class BedTransferExecuteTask {

    @Autowired
    private BedTransferService bedTransferService;

    @Scheduled(fixedDelay = 30000L, initialDelay = 15000L)
    public void run() {
        try {
            bedTransferService.executeDuePendingTransfers();
        } catch (Exception e) {
            log.warn("扫描执行预约调床任务异常: {}", e.getMessage());
        }
    }
}
