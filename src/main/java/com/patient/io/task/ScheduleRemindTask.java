package com.patient.io.task;

import com.patient.io.common.TenantContext;
import com.patient.io.mapper.NurseScheduleMapper;
import com.patient.io.service.MiniappSubscribeService;
import com.patient.io.service.ScheduleService;
import com.patient.io.service.WechatNoticeService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 护士排班上班前微信提醒定时任务：
 * - 常规班次：上班前 3 小时推送微信模板消息（例如 11:30 班 -> 08:30、19:30 夜班 -> 16:30）
 * - 早班特殊处理：提前 3 小时若落在凌晨 00:00~05:59（如 07:30 班 -> 04:30），自动调整为前一天晚上 21:00 推送
 * - 防重：通过 nurse_schedule_remind_log 唯一键 (nurse_id, schedule_date, shift_code) 确保同一班次仅推一次
 */
@Slf4j
@Component
public class ScheduleRemindTask {

    private static final DateTimeFormatter HH_MM = DateTimeFormatter.ofPattern("HH:mm");
    private static final DateTimeFormatter WX_TIME_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    @Autowired
    private NurseScheduleMapper nurseScheduleMapper;

    @Autowired
    private ScheduleService scheduleService;

    @Autowired
    private WechatNoticeService wechatNoticeService;

    @Autowired
    private MiniappSubscribeService miniappSubscribeService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Value("${schedule.remind.enabled:true}")
    private boolean enabled = true;

    @Scheduled(cron = "0 */5 * * * ?")
    public void scanAndSendShiftReminders() {
        if (!enabled) {
            return;
        }
        TenantContext.setIgnoreTenant(true);
        try {
            processRemindersAt(LocalDateTime.now());
        } finally {
            TenantContext.clear();
        }
    }

    /**
     * 核心扫描与推送逻辑（传入时间便于单元测试）
     */
    public int processRemindersAt(LocalDateTime now) {
        LocalDate today = now.toLocalDate();
        LocalDate tomorrow = today.plusDays(1);

        List<Map<String, Object>> rows;
        try {
            rows = nurseScheduleMapper.selectWorkSchedulesForRemind(today, tomorrow);
        } catch (Exception e) {
            log.warn("扫描排班提醒失败: {}", e.getMessage());
            return 0;
        }
        if (rows == null || rows.isEmpty()) {
            return 0;
        }

        int sentCount = 0;
        for (Map<String, Object> r : rows) {
            try {
                if (trySendSingle(r, now)) {
                    sentCount++;
                }
            } catch (Exception e) {
                log.warn("单条排班提醒处理异常: scheduleId={}, err={}", r.get("id"), e.getMessage());
            }
        }
        if (sentCount > 0) {
            log.info("排班上班前提醒扫描完成，本次推送 {} 条", sentCount);
        }
        return sentCount;
    }

    @SuppressWarnings("unchecked")
    private boolean trySendSingle(Map<String, Object> r, LocalDateTime now) {
        Long scheduleId = toLong(r.get("id"));
        Long hospitalId = toLong(r.get("hospital_id"));
        Long wardId = toLong(r.get("ward_id"));
        Long nurseId = toLong(r.get("nurse_id"));
        if (nurseId == null || r.get("schedule_date") == null || r.get("shift_code") == null) {
            return false;
        }

        LocalDate scheduleDate = LocalDate.parse(String.valueOf(r.get("schedule_date")));
        String shiftCode = String.valueOf(r.get("shift_code"));
        String segmentsJson = r.get("segments_json") == null ? null : String.valueOf(r.get("segments_json"));

        LocalTime startTime = scheduleService.resolveShiftStartTime(shiftCode, segmentsJson);
        if (startTime == null) {
            return false;
        }
        ScheduleService.RemindSchedule rs = scheduleService.computeRemindSchedule(scheduleDate, startTime);
        if (rs == null) {
            return false;
        }

        // 仅在 [remindAt, shiftStart) 窗口内触发，防止未到点提前发或过点补发
        if (now.isBefore(rs.getRemindAt()) || !now.isBefore(rs.getShiftStart())) {
            return false;
        }

        if (alreadySent(nurseId, scheduleDate, shiftCode)) {
            return false;
        }

        String wardName = strOrDefault(r.get("ward_name"), "所属病区");
        String realName = strOrDefault(r.get("real_name"), "值班护士");
        String shiftName = strOrDefault(r.get("shift_name"), shiftCode);
        String dutyGroupName = r.get("duty_group_name") == null ? "" : String.valueOf(r.get("duty_group_name")).trim();
        String bedRange = r.get("bed_range") == null ? "" : String.valueOf(r.get("bed_range")).trim();
        Long dutyGroupId = toLong(r.get("duty_group_id"));

        // 解析上一班交班护士（优先同责任组）
        String prevSummary = "暂未排班";
        if (wardId != null) {
            Map<String, Object> neighbors = scheduleService.buildShiftNeighbors(
                    wardId, scheduleDate, shiftCode, dutyGroupId, nurseId);
            List<Map<String, Object>> prevNurses = (List<Map<String, Object>>) neighbors.get("prevNurses");
            prevSummary = formatPrevNurses(prevNurses);
        }

        String title = rs.isEarlyShiftAdjusted() ? "明日早班排班提醒" : "上班前排班提醒";
        StringBuilder bedInfo = new StringBuilder(wardName);
        if (!dutyGroupName.isEmpty()) {
            bedInfo.append(" · ").append(dutyGroupName);
        }
        if (!bedRange.isEmpty()) {
            bedInfo.append("(").append(bedRange).append("床)");
        }
        String nurseAndShift = realName + " · " + shiftName;
        String dateLabel = scheduleDate.equals(now.toLocalDate()) ? "今日" : "明日";
        String content = String.format("您%s %s 上班（%s），上一班交班人：%s",
                dateLabel,
                startTime.format(HH_MM),
                rs.isEarlyShiftAdjusted() ? "早班前晚提醒" : "上班前3小时提醒",
                prevSummary);
        String remark = "请提前做好接班准备，可在小程序「我的排班」查看完整上下班交接信息";

        boolean ok = wechatNoticeService.sendToNurseOrAdmins(
                nurseId, title, bedInfo.toString(), nurseAndShift, content, remark);

        Map<String, String> miniData = new LinkedHashMap<>();
        miniData.put("time3", rs.getShiftStart().format(WX_TIME_FMT));
        miniData.put("thing1", bedInfo.toString());
        miniData.put("thing2", realName + "·" + shiftName + (rs.isEarlyShiftAdjusted() ? "（早班提醒）" : ""));
        boolean miniOk = miniappSubscribeService.sendToNurse(
                nurseId, MiniappSubscribeService.KEY_SCHEDULE, miniData, "pages/schedule/index");

        boolean finalOk = ok || miniOk;
        recordRemindLog(scheduleId, hospitalId == null ? 1L : hospitalId, wardId, nurseId,
                scheduleDate, shiftCode, rs.getShiftStart(), rs.getRemindAt(), finalOk, content);
        return finalOk;
    }

    private String formatPrevNurses(List<Map<String, Object>> prevNurses) {
        if (prevNurses == null || prevNurses.isEmpty()) {
            return "暂未排班";
        }
        List<String> names = new ArrayList<>();
        // 优先展示同责任组，若无同组则取前 3 位
        for (Map<String, Object> n : prevNurses) {
            if (Boolean.TRUE.equals(n.get("sameGroup"))) {
                names.add(formatNurseLabel(n));
            }
        }
        if (names.isEmpty()) {
            for (int i = 0; i < Math.min(3, prevNurses.size()); i++) {
                names.add(formatNurseLabel(prevNurses.get(i)));
            }
            if (prevNurses.size() > 3) {
                names.add("等" + prevNurses.size() + "人");
            }
        }
        return String.join("、", names);
    }

    private String formatNurseLabel(Map<String, Object> n) {
        String name = strOrDefault(n.get("realName"), "护士");
        String sn = n.get("shiftName") == null ? "" : String.valueOf(n.get("shiftName"));
        String dg = n.get("dutyGroupName") == null ? "" : String.valueOf(n.get("dutyGroupName"));
        if (!dg.isEmpty()) {
            return name + "(" + dg + "/" + sn + ")";
        }
        return sn.isEmpty() ? name : name + "(" + sn + ")";
    }

    private boolean alreadySent(Long nurseId, LocalDate scheduleDate, String shiftCode) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM nurse_schedule_remind_log WHERE nurse_id = ? AND schedule_date = ? AND shift_code = ?",
                Integer.class, nurseId, java.sql.Date.valueOf(scheduleDate), shiftCode);
        return count != null && count > 0;
    }

    private void recordRemindLog(Long scheduleId, Long hospitalId, Long wardId, Long nurseId,
                                 LocalDate scheduleDate, String shiftCode,
                                 LocalDateTime shiftStart, LocalDateTime remindAt,
                                 boolean ok, String remark) {
        String safeRemark = remark != null && remark.length() > 240 ? remark.substring(0, 240) : remark;
        jdbcTemplate.update(
                "INSERT IGNORE INTO nurse_schedule_remind_log " +
                        "(schedule_id, hospital_id, ward_id, nurse_id, schedule_date, shift_code, shift_start_time, remind_time, status, remark) " +
                        "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                scheduleId, hospitalId, wardId, nurseId,
                java.sql.Date.valueOf(scheduleDate), shiftCode,
                Timestamp.valueOf(shiftStart), Timestamp.valueOf(remindAt),
                ok ? 1 : 0, safeRemark);
    }

    private static Long toLong(Object o) {
        if (o == null) return null;
        if (o instanceof Number) return ((Number) o).longValue();
        try {
            return Long.parseLong(String.valueOf(o));
        } catch (Exception e) {
            return null;
        }
    }

    private static String strOrDefault(Object o, String def) {
        if (o == null) return def;
        String s = String.valueOf(o).trim();
        return s.isEmpty() ? def : s;
    }
}
