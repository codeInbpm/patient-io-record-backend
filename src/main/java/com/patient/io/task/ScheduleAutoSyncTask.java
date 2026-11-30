package com.patient.io.task;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.patient.io.dto.ScheduleDtos;
import com.patient.io.entity.Ward;
import com.patient.io.mapper.WardMapper;
import com.patient.io.service.ScheduleService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * 每日晨间 07:30 自动按当日排班表同步各病区床位与责任护士，
 * 护士长排好一周班后无需每天手动点击「同步到床位」。
 */
@Slf4j
@Component
public class ScheduleAutoSyncTask {

    @Autowired
    private WardMapper wardMapper;

    @Autowired
    private ScheduleService scheduleService;

    @Scheduled(cron = "0 30 7 * * ?")
    public void syncTodayAllWards() {
        String today = LocalDate.now().toString();
        List<Ward> wards = wardMapper.selectList(new LambdaQueryWrapper<Ward>().eq(Ward::getStatus, 1));
        if (wards == null || wards.isEmpty()) {
            return;
        }
        for (Ward w : wards) {
            try {
                ScheduleDtos.SyncBedsRequest req = new ScheduleDtos.SyncBedsRequest();
                req.setWardId(w.getId());
                req.setScheduleDate(today);
                req.setReplaceAll(true);
                Map<String, Object> res = scheduleService.syncScheduleToBeds(req);
                int beds = ((Number) res.getOrDefault("bedBoundCount", 0)).intValue();
                if (beds > 0) {
                    log.info("每日排班自动同步完成: wardId={}, date={}, boundBeds={}", w.getId(), today, beds);
                }
            } catch (Exception e) {
                log.warn("每日排班自动同步跳过: wardId={}, err={}", w.getId(), e.getMessage());
            }
        }
    }
}
