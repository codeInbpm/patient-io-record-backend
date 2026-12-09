package com.patient.io.task;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.patient.io.common.TenantContext;
import com.patient.io.entity.SysUser;
import com.patient.io.entity.UserSubscribeQuota;
import com.patient.io.mapper.SysUserMapper;
import com.patient.io.mapper.UserSubscribeQuotaMapper;
import com.patient.io.service.MiniappSubscribeService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 出入量定时记录提醒任务（模板 C：护理记录生成通知）
 * 每日 09:00、15:00、21:00 触发一次，向蓄水池有额度且开启提醒的用户发送出入量记录提醒
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class FluidRemindTask {

    private static final DateTimeFormatter WX_TIME_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private final UserSubscribeQuotaMapper quotaMapper;
    private final SysUserMapper sysUserMapper;
    private final MiniappSubscribeService miniappSubscribeService;

    @Value("${fluid.remind.enabled:true}")
    private boolean enabled;

    @Scheduled(cron = "0 0 9,15,21 * * ?")
    public void sendFluidRecordReminders() {
        if (!enabled) {
            return;
        }
        TenantContext.setIgnoreTenant(true);
        try {
            doSendFluidRecordReminders();
        } finally {
            TenantContext.clear();
        }
    }

    private void doSendFluidRecordReminders() {
        List<UserSubscribeQuota> candidates = quotaMapper.selectList(
                new LambdaQueryWrapper<UserSubscribeQuota>()
                        .eq(UserSubscribeQuota::getTemplateKey, MiniappSubscribeService.KEY_IO_RECORD)
                        .gt(UserSubscribeQuota::getRemainCount, 0)
                        .eq(UserSubscribeQuota::getRemindEnabled, 1));
        if (candidates == null || candidates.isEmpty()) {
            return;
        }

        LocalDateTime now = LocalDateTime.now();
        String timeStr = now.format(WX_TIME_FMT);
        int hour = now.getHour();
        String periodTip = hour < 12 ? "上午饮水与排尿记录" : (hour < 18 ? "下午出入量核对记录" : "晚间24小时出入量汇总");

        int sent = 0;
        for (UserSubscribeQuota q : candidates) {
            try {
                SysUser user = sysUserMapper.selectById(q.getUserId());
                if (user == null || Integer.valueOf(0).equals(user.getStatus())
                        || !Integer.valueOf(1).equals(user.getBindStatus())) {
                    continue;
                }
                boolean isPatient = "PATIENT".equalsIgnoreCase(user.getRole());
                String page = isPatient ? "pages/patient-view/home" : "pages/index/index";
                String recorder = isPatient ? "患者/家属端" : "值班护理人员";

                Map<String, String> data = new LinkedHashMap<>();
                data.put("thing4", "出入量定时记录提醒");
                data.put("thing3", periodTip);
                data.put("time6", timeStr);
                data.put("thing5", recorder);

                if (miniappSubscribeService.sendToUser(user.getId(), MiniappSubscribeService.KEY_IO_RECORD, data, page)) {
                    sent++;
                }
            } catch (Exception e) {
                log.warn("出入量定时提醒发送异常 userId={}, err={}", q.getUserId(), e.getMessage());
            }
        }
        if (sent > 0) {
            log.info("出入量定时提醒发送完成，本次共发送 {} 条", sent);
        }
    }
}
