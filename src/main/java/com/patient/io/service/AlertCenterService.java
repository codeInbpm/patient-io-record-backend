package com.patient.io.service;

import com.alibaba.fastjson2.JSONObject;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.patient.io.common.BusinessException;
import com.patient.io.common.TenantContext;
import com.patient.io.common.UserContext;
import com.patient.io.entity.AlertAck;
import com.patient.io.entity.AlertActionLog;
import com.patient.io.entity.Nurse;
import com.patient.io.entity.Patient;
import com.patient.io.entity.SysAdminUser;
import com.patient.io.mapper.AlertAckMapper;
import com.patient.io.mapper.AlertActionLogMapper;
import com.patient.io.mapper.NurseMapper;
import com.patient.io.mapper.PatientMapper;
import com.patient.io.mapper.SysAdminUserMapper;
import com.patient.io.vo.AlertItemVO;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 全局告警中心。
 *
 * 告警不另建流水表：四类异常都可以由业务表实时推导，落表反而会出现「数据修好了、告警还在」。
 * 处置轨迹存 alert_ack（当前状态）+ alert_action_log（只追加的流水），用稳定 key 关联。
 *
 * 闭环链路：通知责任护士 → 护士接单 → 护士上报已处理 → 护士长复核关闭，
 * 若复核超时（默认 6 小时）由定时任务自动关闭，关闭方式记为 AUTO，与手动复核可区分。
 */
@Slf4j
@Service
public class AlertCenterService {

    /** 补液临近结束的提醒阈值（分钟） */
    private static final int INFUSION_WARN_MINUTES = 15;
    /** 夜班交班提醒的起始时间 */
    private static final LocalTime HANDOVER_REMIND_AFTER = LocalTime.of(18, 0);

    @Autowired
    private AlertAckMapper alertAckMapper;

    @Autowired
    private AlertActionLogMapper alertActionLogMapper;

    @Autowired
    private NurseMapper nurseMapper;

    @Autowired
    private PatientMapper patientMapper;

    @Autowired
    private SysAdminUserMapper adminUserMapper;

    @Autowired
    private WechatNoticeService wechatNoticeService;

    /** 上报已处理后多少小时未复核自动关闭 */
    @Value("${alert.auto-close-hours:6}")
    private int autoCloseHours = 6;

    /** 已关闭告警快照保留天数 */
    @Value("${alert.history-days:30}")
    private int historyDays = 30;

    public Map<String, Object> list(Long wardId, String type, String status) {
        List<AlertItemVO> items = new ArrayList<>();
        buildBalanceAlerts(items, wardId);
        buildInfusionAlerts(items, wardId);
        buildAssignAlerts(items, wardId);
        buildHandoverAlerts(items, wardId);

        applyAckStates(items);

        long closedToday = countClosedToday(wardId);
        Map<String, Object> counts = new LinkedHashMap<>();
        counts.put("total", items.size());
        counts.put("open", countByStatus(items, "OPEN"));
        counts.put("notified", countByStatus(items, "NOTIFIED"));
        counts.put("acked", countByStatus(items, "ACKED"));
        counts.put("resolved", countByStatus(items, "RESOLVED"));
        counts.put("closedToday", closedToday);
        counts.put("closed", closedToday);
        counts.put("high", items.stream().filter(i -> "HIGH".equals(i.getLevel()) && !"CLOSED".equals(i.getStatus())).count());
        counts.put("autoCloseHours", autoCloseHours);

        List<AlertItemVO> filtered = new ArrayList<>();
        boolean wantAll = "ALL".equalsIgnoreCase(status);
        for (AlertItemVO item : items) {
            if (type != null && !type.isEmpty() && !"ALL".equalsIgnoreCase(type) && !type.equalsIgnoreCase(item.getType())) {
                continue;
            }
            if (wantAll) {
                filtered.add(item);
                continue;
            }
            if (status != null && !status.isEmpty()) {
                if (!status.equalsIgnoreCase(item.getStatus())) {
                    continue;
                }
            } else if ("CLOSED".equals(item.getStatus())) {
                continue;
            }
            filtered.add(item);
        }

        if ("ALL".equalsIgnoreCase(status) || "CLOSED".equalsIgnoreCase(status)) {
            appendClosedHistory(filtered, wardId);
        }

        fillPrimaryNurses(filtered);

        filtered.sort((a, b) -> {
            int closedDiff = ("CLOSED".equals(a.getStatus()) ? 1 : 0) - ("CLOSED".equals(b.getStatus()) ? 1 : 0);
            if (closedDiff != 0) return closedDiff;
            if (a.isArchived() != b.isArchived()) return a.isArchived() ? 1 : -1;
            int levelDiff = levelWeight(b.getLevel()) - levelWeight(a.getLevel());
            if (levelDiff != 0) return levelDiff;
            return Long.compare(b.getMinutes(), a.getMinutes());
        });

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("items", filtered);
        result.put("counts", counts);
        result.put("generatedAt", LocalDateTime.now());
        return result;
    }

    /** 顶栏铃铛只关心未关闭数量 */
    public Map<String, Object> badge() {
        Map<String, Object> data = list(null, null, null);
        @SuppressWarnings("unchecked")
        Map<String, Object> counts = (Map<String, Object>) data.get("counts");
        int unhandled = ((Number) counts.get("open")).intValue()
                + ((Number) counts.get("notified")).intValue()
                + ((Number) counts.get("acked")).intValue()
                + ((Number) counts.get("resolved")).intValue();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("unhandled", unhandled);
        result.put("high", counts.get("high"));
        return result;
    }

    /** 处置时间线：通知、接单、上报、复核、自动关闭全量可查 */
    public List<Map<String, Object>> timeline(String key) {
        if (key == null || key.isEmpty()) {
            throw new BusinessException("告警标识不能为空");
        }
        return alertAckMapper.selectTimeline(key);
    }

    /**
     * 通知责任护士（管理者不认领，只分派）。
     * 已通知未接单时再次调用即为催办，不改变当前处置状态。
     */
    public void notify(String key, Long assigneeId, String channel) {
        AlertItemVO alert = findByKey(key);
        if (alert == null) {
            throw new BusinessException("这条告警已自动消除，无需通知");
        }
        if ("CLOSED".equals(alert.getStatus())) {
            throw new BusinessException("告警已关闭，无需再次通知");
        }
        NurseTarget target = resolveAssignee(alert, assigneeId);
        if (target == null) {
            throw new BusinessException("该患者尚未指派责任护士，请先到「责任护士分配」指派");
        }
        LocalDateTime now = LocalDateTime.now();
        String first = "OPEN".equals(alert.getStatus()) ? "NOTIFIED" : alert.getStatus();

        AlertAck ack = baseAck(alert, key);
        ack.setAssigneeId(target.id);
        ack.setAssigneeName(target.name);
        ack.setNotifiedAt(now);
        alertAckMapper.upsertNotify(ack);

        String ch = channel == null || channel.isEmpty() ? "WECHAT" : channel;
        try {
            if (!"INBOX".equalsIgnoreCase(ch)) {
                wechatNoticeService.sendToNurseOrAdmins(
                        target.id, "护理风险预警",
                        alert.getBedNo() == null ? "" : alert.getBedNo(),
                        alert.getPatientName() == null ? "" : alert.getPatientName(),
                        alert.getTypeLabel() + "：" + alert.getTitle() + "，已持续 " + durationText(alert.getMinutes()),
                        "请在小程序护士端接单并床旁处置");
            }
        } catch (Exception e) {
            log.warn("告警通知发送失败 key={} 接收人={}: {}", key, target.name, e.getMessage());
        }
        String operator = currentUserName();
        writeLog(key, alert.getType(), "OPEN".equals(alert.getStatus()) ? "NOTIFY" : "REMIND",
                alert.getStatus(), first, operator, UserContext.getRole(),
                target.name, ch, "通知内容：" + alert.getTitle());
        log.info("告警已通知: key={} 接收人={} by={}", key, target.name, operator);
    }

    /** 责任护士接单 */
    public void accept(String key) {
        AlertItemVO alert = findByKey(key);
        if (alert == null) {
            throw new BusinessException("这条告警已自动消除，无需接单");
        }
        if ("CLOSED".equals(alert.getStatus())) {
            throw new BusinessException("告警已关闭，无法接单");
        }
        Long userId = UserContext.getUserId();
        String operator = currentUserName();
        Long assigneeId = alert.getAssigneeId() == null ? userId : alert.getAssigneeId();
        String assigneeName = alert.getAssigneeId() == null ? operator : alert.getAssigneeName();
        LocalDateTime now = LocalDateTime.now();

        AlertAck ack = baseAck(alert, key);
        ack.setAssigneeId(assigneeId);
        ack.setAssigneeName(assigneeName);
        ack.setNotifiedAt(now);
        ack.setAcceptTime(now);
        alertAckMapper.upsertAccept(ack);

        writeLog(key, alert.getType(), "ACCEPT", alert.getStatus(), "ACKED",
                operator, UserContext.getRole(), assigneeName, "APP", "责任护士已接单");
        log.info("告警已接单: key={} by={}", key, assigneeName);
    }

    /**
     * 责任护士上报「已处理」：进入待复核，超过 autoCloseHours 未复核由定时任务自动关闭。
     */
    public void resolve(String key, String note) {
        AlertItemVO alert = findByKey(key);
        if (alert == null) {
            throw new BusinessException("这条告警已自动消除，无需上报");
        }
        if ("CLOSED".equals(alert.getStatus())) {
            throw new BusinessException("告警已关闭，无需重复上报");
        }
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime autoCloseAt = now.plusHours(autoCloseHours);
        String text = note == null ? "" : note.trim();
        String operator = currentUserName();

        AlertAck ack = baseAck(alert, key);
        ack.setAssigneeId(alert.getAssigneeId() == null ? UserContext.getUserId() : alert.getAssigneeId());
        ack.setAssigneeName(alert.getAssigneeName() == null ? operator : alert.getAssigneeName());
        ack.setResolveTime(now);
        ack.setAutoCloseAt(autoCloseAt);
        ack.setNote(text);
        alertAckMapper.upsertResolve(ack);

        writeLog(key, alert.getType(), "RESOLVE", alert.getStatus(), "RESOLVED",
                operator, UserContext.getRole(), alert.getAssigneeName(), "APP",
                "上报已处理：" + text + "；" + autoCloseHours + " 小时内未复核将自动关闭");
        log.info("告警已上报处理: key={} 自动关闭时间={}", key, autoCloseAt);
    }

    /** 护士长/管理员复核后关闭 */
    public void reviewClose(String key, String reason, String note, String measures, Boolean bedsideVerified) {
        AlertItemVO alert = findByKey(key);
        if (alert == null) {
            throw new BusinessException("这条告警已自动消除，无需关闭");
        }
        if ("CLOSED".equals(alert.getStatus())) {
            throw new BusinessException("告警已关闭，无需重复操作");
        }
        doClose(alert, "REVIEW", reason, note, measures, bedsideVerified, "REVIEW_CLOSE", "复核关闭");
    }

    /** 管理者强制关闭（未经护士处置，单独标记，便于统计代关闭率） */
    public void close(String key, String note) {
        AlertItemVO alert = findByKey(key);
        if (alert == null) {
            alert = new AlertItemVO();
            alert.setKey(key);
            alert.setType(key.contains(":") ? key.substring(0, key.indexOf(':')) : "UNKNOWN");
            alert.setLevel("MID");
            alert.setLevelLabel("中");
            alert.setTitle("历史告警（手动关闭）");
        }
        doClose(alert, "FORCE", "MANUAL", note, null, null, "FORCE_CLOSE", "强制关闭");
    }

    private void doClose(AlertItemVO alert, String mode, String reason, String note, String measures,
                         Boolean bedsideVerified, String action, String actionLabel) {
        String key = alert == null ? null : alert.getKey();
        if (key == null) {
            throw new BusinessException("告警标识不能为空");
        }
        LocalDateTime now = LocalDateTime.now();
        String text = note == null ? "" : note.trim();
        Long userId = UserContext.getUserId();
        String role = UserContext.getRole();
        String name = currentUserName();

        AlertAck ack = baseAck(alert, key);
        ack.setOwnerId(userId);
        ack.setOwnerName(name);
        ack.setCloseTime(now);
        ack.setNote(text);
        ack.setCloseMode(mode);
        ack.setCloseReason(reason == null ? "" : reason);
        ack.setCloseNote(text);
        ack.setCloseMeasures(measures == null ? "" : measures);
        ack.setBedsideVerified(Boolean.TRUE.equals(bedsideVerified) ? 1 : 0);
        ack.setCloserId(userId);
        ack.setCloserName(name);
        ack.setCloserRole(role);
        alertAckMapper.upsertClose(ack);

        writeLog(key, alert.getType(), action, alert.getStatus(), "CLOSED",
                name, role, alert.getAssigneeName(), "BACKEND", actionLabel + "：" + text);
        log.info("告警已关闭: key={} mode={} by={}", key, mode, name);
    }

    private AlertAck baseAck(AlertItemVO alert, String key) {
        AlertAck ack = new AlertAck();
        ack.setHospitalId(resolveHospitalId(alert.getPatientId()));
        ack.setAlertKey(key);
        ack.setAlertType(alert.getType());
        ack.setRefId(alert.getRefId());
        ack.setPatientId(alert.getPatientId());
        ack.setWardId(alert.getWardId());
        ack.setLevel(alert.getLevel());
        ack.setSnapshot(snapshotOf(alert));
        return ack;
    }

    /**
     * 自动关闭：责任护士已上报处理，超过约定时限护士长仍未复核。
     */
    public int autoCloseExpired() {
        List<AlertAck> rows = alertAckMapper.selectList(new LambdaQueryWrapper<AlertAck>()
                .select(AlertAck::getAlertKey, AlertAck::getAlertType)
                .eq(AlertAck::getStatus, "RESOLVED")
                .isNotNull(AlertAck::getAutoCloseAt)
                .le(AlertAck::getAutoCloseAt, LocalDateTime.now())
                .last("LIMIT 500"));
        int closed = 0;
        for (AlertAck row : rows) {
            String key = row.getAlertKey();
            String text = "责任护士已上报处理，" + autoCloseHours + " 小时内未复核，系统自动关闭";
            int n = alertAckMapper.autoCloseByKey(key, text);
            if (n > 0) {
                closed++;
                writeLog(key, row.getAlertType(), "AUTO_CLOSE", "RESOLVED", "CLOSED",
                        "系统", "SYSTEM", null, "SYSTEM", text);
            }
        }
        if (closed > 0) {
            log.info("自动关闭超时未复核告警 {} 条", closed);
        }
        return closed;
    }

    // ------------------------------------------------------------------
    // 四类告警的生成
    // ------------------------------------------------------------------

    private void buildBalanceAlerts(List<AlertItemVO> items, Long wardId) {
        List<Map<String, Object>> rows = alertAckMapper.selectBalanceAlertRows(
                LocalDate.now().minusDays(1), wardId, TenantContext.getHospitalId());
        for (Map<String, Object> row : rows) {
            AlertItemVO item = new AlertItemVO();
            Long patientId = toLong(row.get("patient_id"));
            LocalDate date = toDate(row.get("record_date"));
            item.setKey("BALANCE:" + patientId + ":" + date);
            item.setType("BALANCE");
            item.setTypeLabel("出入量失衡");
            item.setPatientId(patientId);
            item.setPatientName(str(row.get("patient_name")));
            item.setBedNo(str(row.get("bed_no")));
            item.setWardId(toLong(row.get("ward_id")));
            item.setWardName(str(row.get("ward_name")));
            item.setRefId(patientId);
            item.setTarget("patient");

            BigDecimal net = decimal(row.get("net_balance"));
            BigDecimal urine = decimal(row.get("urine_output"));
            boolean severe = (urine != null && urine.compareTo(new BigDecimal("400")) < 0)
                    || (net != null && net.compareTo(new BigDecimal("-1000")) < 0);
            item.setLevel(severe ? "HIGH" : "MID");
            item.setLevelLabel(severe ? "高" : "中");
            item.setTitle("24h 净平衡 " + signed(net) + " ml");
            item.setDetail("入 " + plain(row.get("total_intake")) + " / 出 " + plain(row.get("total_output"))
                    + (urine == null ? "" : "，尿量 " + urine.stripTrailingZeros().toPlainString() + " ml")
                    + "（" + date + "）");
            item.setOccurredAt(toLocalDateTime(row.get("update_time")));
            fillMinutes(item);
            item.setStatus("OPEN");
            items.add(item);
        }
    }

    private void buildInfusionAlerts(List<AlertItemVO> items, Long wardId) {
        LocalDateTime deadline = LocalDateTime.now().plusMinutes(INFUSION_WARN_MINUTES);
        List<Map<String, Object>> rows = alertAckMapper.selectInfusionAlertRows(
                deadline, wardId, TenantContext.getHospitalId());
        for (Map<String, Object> row : rows) {
            AlertItemVO item = new AlertItemVO();
            Long id = toLong(row.get("id"));
            LocalDateTime endTime = toLocalDateTime(row.get("estimated_end_time"));
            long lateMinutes = endTime == null ? 0 : Duration.between(endTime, LocalDateTime.now()).toMinutes();
            boolean timeout = lateMinutes > 0;

            item.setKey("INFUSION:" + id);
            item.setType("INFUSION");
            item.setTypeLabel("补液超时");
            item.setPatientId(toLong(row.get("patient_id")));
            item.setPatientName(str(row.get("patient_name")));
            item.setBedNo(str(row.get("bed_no")));
            item.setWardId(toLong(row.get("ward_id")));
            item.setWardName(str(row.get("ward_name")));
            item.setRefId(id);
            item.setTarget("infusion");
            item.setLevel(timeout ? "HIGH" : "MID");
            item.setLevelLabel(timeout ? "高" : "中");
            item.setTitle(timeout ? "已超时 " + lateMinutes + " 分钟未拔针" : "剩余不足 " + INFUSION_WARN_MINUTES + " 分钟");
            item.setDetail(str(row.get("usage_type")) + " " + plain(row.get("capacity")) + " ml，预计 "
                    + (endTime == null ? "-" : endTime.toLocalTime().withNano(0)));
            item.setOccurredAt(endTime);
            fillMinutes(item);
            item.setStatus("OPEN");
            items.add(item);
        }
    }

    private void buildAssignAlerts(List<AlertItemVO> items, Long wardId) {
        List<Map<String, Object>> rows = alertAckMapper.selectAssignAlertRows(
                wardId, TenantContext.getHospitalId());
        for (Map<String, Object> row : rows) {
            AlertItemVO item = new AlertItemVO();
            Long patientId = toLong(row.get("patient_id"));
            item.setKey("ASSIGN:" + patientId + ":" + LocalDate.now());
            item.setType("ASSIGN");
            item.setTypeLabel("未指派责任护士");
            item.setPatientId(patientId);
            item.setPatientName(str(row.get("patient_name")));
            item.setBedNo(str(row.get("bed_no")));
            item.setWardId(toLong(row.get("ward_id")));
            item.setWardName(str(row.get("ward_name")));
            item.setRefId(patientId);
            item.setTarget("assignment");
            item.setLevel("MID");
            item.setLevelLabel("中");
            item.setTitle("床位未指派责任护士");
            item.setDetail("入院 " + toDate(row.get("create_time")) + "，患者异常时找不到第一责任人");
            item.setOccurredAt(toLocalDateTime(row.get("create_time")));
            fillMinutes(item);
            item.setStatus("OPEN");
            items.add(item);
        }
    }

    private void buildHandoverAlerts(List<AlertItemVO> items, Long wardId) {
        if (LocalTime.now().isBefore(HANDOVER_REMIND_AFTER)) {
            return;
        }
        LocalDate today = LocalDate.now();
        List<Map<String, Object>> rows = alertAckMapper.selectHandoverAlertRows(
                today, wardId, TenantContext.getHospitalId());
        for (Map<String, Object> row : rows) {
            int patientCount = ((Number) row.get("patient_count")).intValue();
            if (patientCount == 0) {
                continue;
            }
            String handoverStatus = str(row.get("status"));
            if ("SUBMITTED".equals(handoverStatus) || "LOCKED".equals(handoverStatus) || "CONFIRMED".equals(handoverStatus)) {
                continue;
            }
            AlertItemVO item = new AlertItemVO();
            Long ward = toLong(row.get("ward_id"));
            item.setKey("HANDOVER:" + ward + ":" + today);
            item.setType("HANDOVER");
            item.setTypeLabel("交班未提交");
            item.setWardId(ward);
            item.setWardName(str(row.get("ward_name")));
            item.setRefId(toLong(row.get("handover_id")));
            item.setTarget("handover");
            item.setLevel("HIGH");
            item.setLevelLabel("高");
            item.setTitle("夜班交班仍未提交");
            item.setDetail("在院 " + patientCount + " 人，" + (handoverStatus.isEmpty() ? "尚未创建交班记录" : "当前为草稿"));
            item.setOccurredAt(LocalDateTime.of(today, HANDOVER_REMIND_AFTER));
            fillMinutes(item);
            item.setStatus("OPEN");
            items.add(item);
        }
    }

    // ------------------------------------------------------------------
    // 辅助
    // ------------------------------------------------------------------

    private void applyAckStates(List<AlertItemVO> items) {
        if (items.isEmpty()) {
            return;
        }
        List<String> keys = new ArrayList<>();
        for (AlertItemVO item : items) {
            keys.add(item.getKey());
        }
        Map<String, AlertAck> ackMap = new LinkedHashMap<>();
        for (int start = 0; start < keys.size(); start += 500) {
            List<String> chunk = keys.subList(start, Math.min(start + 500, keys.size()));
            List<AlertAck> rows = alertAckMapper.selectList(new LambdaQueryWrapper<AlertAck>()
                    .in(AlertAck::getAlertKey, chunk));
            for (AlertAck row : rows) {
                ackMap.put(row.getAlertKey(), row);
            }
        }
        for (AlertItemVO item : items) {
            AlertAck ack = ackMap.get(item.getKey());
            if (ack == null) {
                item.setStatus("OPEN");
                item.setStatusLabel("待通知");
                continue;
            }
            String status = str(ack.getStatus());
            item.setStatus(status.isEmpty() ? "OPEN" : status);
            item.setOwnerName(str(ack.getOwnerName()));
            item.setAckTime(ack.getAckTime());
            item.setCloseTime(ack.getCloseTime());
            item.setNote(str(ack.getNote()));

            item.setAssigneeId(ack.getAssigneeId());
            item.setAssigneeName(str(ack.getAssigneeName()));
            item.setNotifiedAt(ack.getNotifiedAt());
            item.setAcceptTime(ack.getAcceptTime());
            item.setResolveTime(ack.getResolveTime());
            item.setAutoCloseAt(ack.getAutoCloseAt());
            item.setCloseMode(str(ack.getCloseMode()));
            item.setCloseModeLabel(closeModeLabel(item.getCloseMode()));
            item.setCloseReason(str(ack.getCloseReason()));
            item.setCloseNote(str(ack.getCloseNote()));
            item.setCloseMeasures(str(ack.getCloseMeasures()));
            item.setBedsideVerified(ack.getBedsideVerified() != null && ack.getBedsideVerified() == 1);
            item.setCloserName(str(ack.getCloserName()));
            item.setCloserRole(str(ack.getCloserRole()));
            item.setStatusLabel(statusLabel(item.getStatus()));
        }
    }

    /** 用快照还原已关闭、且实时规则不再产出的历史告警 */
    private void appendClosedHistory(List<AlertItemVO> filtered, Long wardId) {
        LocalDateTime since = LocalDate.now().minusDays(Math.max(historyDays, 1)).atStartOfDay();
        LambdaQueryWrapper<AlertAck> qw = new LambdaQueryWrapper<AlertAck>()
                .eq(AlertAck::getStatus, "CLOSED")
                .ge(AlertAck::getCloseTime, since);
        if (wardId != null) {
            qw.eq(AlertAck::getWardId, wardId);
        }
        qw.orderByDesc(AlertAck::getCloseTime).last("LIMIT 300");

        List<String> exists = new ArrayList<>();
        for (AlertItemVO item : filtered) {
            exists.add(item.getKey());
        }
        for (AlertAck row : alertAckMapper.selectList(qw)) {
            String key = str(row.getAlertKey());
            if (key.isEmpty() || exists.contains(key)) {
                continue;
            }
            AlertItemVO item = restore(key, str(row.getSnapshot()));
            if (item == null) {
                continue;
            }
            item.setArchived(true);
            item.setStatus("CLOSED");
            item.setStatusLabel("已关闭");
            item.setCloseTime(row.getCloseTime());
            item.setCloseMode(str(row.getCloseMode()));
            item.setCloseModeLabel(closeModeLabel(item.getCloseMode()));
            item.setCloseReason(str(row.getCloseReason()));
            item.setCloseNote(str(row.getCloseNote()));
            item.setCloseMeasures(str(row.getCloseMeasures()));
            item.setBedsideVerified(row.getBedsideVerified() != null && row.getBedsideVerified() == 1);
            item.setCloserName(str(row.getCloserName()));
            item.setCloserRole(str(row.getCloserRole()));
            item.setAssigneeName(str(row.getAssigneeName()));
            item.setAssigneeId(row.getAssigneeId());
            item.setResolveTime(row.getResolveTime());
            item.setMinutes(0);
            filtered.add(item);
        }
    }

    private AlertItemVO restore(String key, String snapshot) {
        AlertItemVO item = new AlertItemVO();
        item.setKey(key);
        if (snapshot == null || snapshot.isEmpty()) {
            item.setType(key.contains(":") ? key.substring(0, key.indexOf(':')) : "UNKNOWN");
            item.setTitle("历史告警（无快照）");
            item.setDetail("该告警关闭时未留存快照，仅保留处置记录");
            item.setLevel("MID");
            item.setLevelLabel("中");
            return item;
        }
        try {
            JSONObject json = JSONObject.parseObject(snapshot);
            item.setType(json.getString("type"));
            item.setTypeLabel(json.getString("typeLabel"));
            item.setLevel(json.getString("level"));
            item.setLevelLabel(json.getString("levelLabel"));
            item.setTitle(json.getString("title"));
            item.setDetail(json.getString("detail"));
            item.setPatientId(json.getLong("patientId"));
            item.setPatientName(json.getString("patientName"));
            item.setBedNo(json.getString("bedNo"));
            item.setWardId(json.getLong("wardId"));
            item.setWardName(json.getString("wardName"));
            item.setRefId(json.getLong("refId"));
            item.setTarget(json.getString("target"));
            String occurred = json.getString("occurredAt");
            if (occurred != null && !occurred.isEmpty()) {
                item.setOccurredAt(LocalDateTime.parse(occurred));
            }
            return item;
        } catch (Exception e) {
            log.debug("告警快照解析失败 key={}: {}", key, e.getMessage());
            return null;
        }
    }

    private String snapshotOf(AlertItemVO alert) {
        try {
            JSONObject json = new JSONObject();
            json.put("type", alert.getType());
            json.put("typeLabel", alert.getTypeLabel());
            json.put("level", alert.getLevel());
            json.put("levelLabel", alert.getLevelLabel());
            json.put("title", alert.getTitle());
            json.put("detail", alert.getDetail());
            json.put("patientId", alert.getPatientId());
            json.put("patientName", alert.getPatientName());
            json.put("bedNo", alert.getBedNo());
            json.put("wardId", alert.getWardId());
            json.put("wardName", alert.getWardName());
            json.put("refId", alert.getRefId());
            json.put("target", alert.getTarget());
            json.put("occurredAt", alert.getOccurredAt() == null ? null : alert.getOccurredAt().toString());
            return json.toJSONString();
        } catch (Exception e) {
            return null;
        }
    }

    /** 处置流水：只追加，任何关闭/通知动作都必须留痕 */
    private void writeLog(String key, String type, String action, String from, String to,
                          String operatorName, String role, String targetName, String channel, String note) {
        try {
            AlertActionLog logEntity = new AlertActionLog();
            logEntity.setHospitalId(TenantContext.getHospitalId() == null ? 1L : TenantContext.getHospitalId());
            logEntity.setAlertKey(key);
            logEntity.setAlertType(type);
            logEntity.setAction(action);
            logEntity.setFromStatus(from);
            logEntity.setToStatus(to);
            logEntity.setOperatorId("SYSTEM".equals(role) ? null : UserContext.getUserId());
            logEntity.setOperatorName(operatorName);
            logEntity.setOperatorRole(role);
            logEntity.setTargetName(targetName);
            logEntity.setChannel(channel);
            logEntity.setNote(note == null || note.length() <= 500 ? note : note.substring(0, 500));
            alertActionLogMapper.insert(logEntity);
        } catch (Exception e) {
            log.error("告警处置流水写入失败 key={} action={}: {}", key, action, e.getMessage());
        }
    }

    /** 责任护士：优先显式指定，否则取该患者的分配关系 */
    private NurseTarget resolveAssignee(AlertItemVO alert, Long assigneeId) {
        if (assigneeId != null) {
            try {
                Nurse nurse = nurseMapper.selectById(assigneeId);
                if (nurse == null || str(nurse.getRealName()).isEmpty()) {
                    return null;
                }
                NurseTarget t = new NurseTarget();
                t.id = nurse.getId();
                t.name = nurse.getRealName();
                return t;
            } catch (Exception e) {
                return null;
            }
        }
        if (alert.getPatientId() == null) {
            return null;
        }
        try {
            List<Map<String, Object>> rows = alertAckMapper.selectPrimaryNursesByPatientIds(
                    Collections.singletonList(alert.getPatientId()));
            if (rows == null || rows.isEmpty()) {
                return null;
            }
            Map<String, Object> row = rows.get(0);
            String name = str(row.get("real_name"));
            if (name.isEmpty()) {
                return null;
            }
            NurseTarget t = new NurseTarget();
            t.id = toLong(row.get("id"));
            t.name = name;
            return t;
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 批量补齐患者当前的责任护士。
     */
    private void fillPrimaryNurses(List<AlertItemVO> items) {
        List<Long> ids = new ArrayList<>();
        for (AlertItemVO item : items) {
            if (item.getPatientId() != null && !ids.contains(item.getPatientId())) {
                ids.add(item.getPatientId());
            }
        }
        if (ids.isEmpty()) {
            return;
        }
        Map<Long, NurseTarget> nurseMap = new HashMap<>();
        for (int start = 0; start < ids.size(); start += 500) {
            List<Long> chunk = ids.subList(start, Math.min(start + 500, ids.size()));
            List<Map<String, Object>> rows = alertAckMapper.selectPrimaryNursesByPatientIds(chunk);
            for (Map<String, Object> row : rows) {
                Long patientId = toLong(row.get("patient_id"));
                if (patientId == null || nurseMap.containsKey(patientId)) {
                    continue;
                }
                String name = str(row.get("real_name"));
                if (name.isEmpty()) {
                    continue;
                }
                NurseTarget target = new NurseTarget();
                target.id = toLong(row.get("id"));
                target.name = name;
                nurseMap.put(patientId, target);
            }
        }
        for (AlertItemVO item : items) {
            NurseTarget target = item.getPatientId() == null ? null : nurseMap.get(item.getPatientId());
            if (target != null) {
                item.setPrimaryNurseId(target.id);
                item.setPrimaryNurseName(target.name);
            }
        }
    }

    private long countClosedToday(Long wardId) {
        try {
            LambdaQueryWrapper<AlertAck> qw = new LambdaQueryWrapper<AlertAck>()
                    .eq(AlertAck::getStatus, "CLOSED")
                    .ge(AlertAck::getCloseTime, LocalDate.now().atStartOfDay());
            if (wardId != null) {
                qw.eq(AlertAck::getWardId, wardId);
            }
            Long n = alertAckMapper.selectCount(qw);
            return n == null ? 0 : n;
        } catch (Exception e) {
            return 0;
        }
    }

    private static String statusLabel(String status) {
        switch (status) {
            case "NOTIFIED": return "已通知待接单";
            case "ACKED": return "处置中";
            case "RESOLVED": return "待复核";
            case "CLOSED": return "已关闭";
            default: return "待通知";
        }
    }

    private static String closeModeLabel(String mode) {
        if (mode == null || mode.isEmpty()) {
            return "";
        }
        switch (mode) {
            case "REVIEW": return "手动复核关闭";
            case "AUTO": return "超时自动关闭";
            case "FORCE": return "强制关闭";
            default: return "已关闭";
        }
    }

    private static String durationText(long minutes) {
        if (minutes < 60) return minutes + " 分钟";
        if (minutes < 1440) return (minutes / 60) + " 小时";
        return (minutes / 1440) + " 天";
    }

    private static class NurseTarget {
        private Long id;
        private String name;
    }

    private AlertItemVO findByKey(String key) {
        if (key == null || key.isEmpty()) {
            throw new BusinessException("告警标识不能为空");
        }
        Map<String, Object> data = list(null, null, "ALL");
        @SuppressWarnings("unchecked")
        List<AlertItemVO> items = (List<AlertItemVO>) data.get("items");
        for (AlertItemVO item : items) {
            if (key.equals(item.getKey())) {
                return item;
            }
        }
        return null;
    }

    private Long resolveHospitalId(Long patientId) {
        Long hospitalId = TenantContext.getHospitalId();
        if (hospitalId != null) {
            return hospitalId;
        }
        if (patientId != null) {
            try {
                Patient patient = patientMapper.selectById(patientId);
                if (patient != null && patient.getHospitalId() != null) {
                    return patient.getHospitalId();
                }
            } catch (Exception ignored) {
                // 患者不存在时退回默认租户
            }
        }
        return 1L;
    }

    private String currentUserName() {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            return "系统";
        }
        String role = UserContext.getRole();
        try {
            if ("SUPER_ADMIN".equals(role) || "HOSPITAL_ADMIN".equals(role)) {
                SysAdminUser admin = adminUserMapper.selectById(userId);
                return admin == null ? null : admin.getRealName();
            }
            Nurse nurse = nurseMapper.selectById(userId);
            return nurse == null ? null : nurse.getRealName();
        } catch (Exception e) {
            return "操作人#" + userId;
        }
    }

    private static void fillMinutes(AlertItemVO item) {
        if (item.getOccurredAt() == null) {
            item.setMinutes(0);
            return;
        }
        item.setMinutes(Math.max(0, Duration.between(item.getOccurredAt(), LocalDateTime.now()).toMinutes()));
    }

    private static long countByStatus(List<AlertItemVO> items, String status) {
        return items.stream().filter(i -> status.equals(i.getStatus())).count();
    }

    private static int levelWeight(String level) {
        if ("HIGH".equalsIgnoreCase(level)) return 3;
        if ("LOW".equalsIgnoreCase(level)) return 1;
        return 2;
    }

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o);
    }

    private static String plain(Object o) {
        if (o == null) return "0";
        try {
            return new BigDecimal(String.valueOf(o)).stripTrailingZeros().toPlainString();
        } catch (Exception e) {
            return String.valueOf(o);
        }
    }

    private static String signed(BigDecimal value) {
        if (value == null) return "0";
        String s = value.stripTrailingZeros().toPlainString();
        return value.signum() > 0 ? "+" + s : s;
    }

    private static BigDecimal decimal(Object o) {
        if (o == null) return null;
        try {
            return new BigDecimal(String.valueOf(o));
        } catch (Exception e) {
            return null;
        }
    }

    private static Long toLong(Object o) {
        if (o == null) return null;
        if (o instanceof Number) return ((Number) o).longValue();
        try {
            return Long.valueOf(String.valueOf(o));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static LocalDate toDate(Object o) {
        if (o == null) return null;
        if (o instanceof Date) return ((Date) o).toLocalDate();
        if (o instanceof LocalDate) return (LocalDate) o;
        try {
            return LocalDate.parse(String.valueOf(o).substring(0, 10));
        } catch (Exception e) {
            return null;
        }
    }

    private static LocalDateTime toLocalDateTime(Object o) {
        if (o == null) return null;
        if (o instanceof Timestamp) return ((Timestamp) o).toLocalDateTime();
        if (o instanceof LocalDateTime) return (LocalDateTime) o;
        try {
            return Timestamp.valueOf(String.valueOf(o)).toLocalDateTime();
        } catch (Exception e) {
            return null;
        }
    }
}
