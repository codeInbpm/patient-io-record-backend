package com.patient.io.service;

import com.patient.io.dto.SubscribeReportDTO;
import com.patient.io.dto.SubscribeToggleDTO;

import java.util.Map;

public interface MiniappSubscribeService {

    String KEY_INFUSION = "INFUSION";
    String KEY_SCHEDULE = "SCHEDULE";
    String KEY_IO_RECORD = "IO_RECORD";

    /**
     * 获取当前登录小程序用户的订阅消息配额与开关状态
     */
    Map<String, Object> getMyStatus();

    /**
     * 上报前端 requestSubscribeMessage 结果（静默蓄水 / 手动补充）
     */
    Map<String, Object> reportSubscribe(SubscribeReportDTO dto);

    /**
     * 开关某类提醒
     */
    void toggleRemind(SubscribeToggleDTO dto);

    /**
     * 向指定 sys_user.id 发送小程序订阅消息
     */
    boolean sendToUser(Long sysUserId, String templateKey, Map<String, String> dataMap, String page);

    /**
     * 向指定护士（通过 nurse.boundUserId 映射 sys_user.id）发送小程序订阅消息
     */
    boolean sendToNurse(Long nurseId, String templateKey, Map<String, String> dataMap, String page);
}
