package com.patient.io.service;

import com.alibaba.fastjson2.JSONObject;
import com.patient.io.common.BusinessException;
import com.patient.io.common.TenantContext;
import com.patient.io.common.UserContext;
import com.patient.io.vo.AlertItemVO;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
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
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private WechatNoticeService wechatNoticeService;

    /** 上报已处理后多少小时未复核自动关闭 */
    @Value("${alert.auto-close-hours:6}")
    private int autoCloseHours;

    /** 已关闭告警快照保留天数 */
    @Value("${alert.history-days:30}")
    private int historyDays;

    public Map<String, Object> list(Long wardId, String type, String status) {
        List<AlertItemVO> items = new ArrayList<>();
        buildBalanceAlerts(items, wardId);
        buildInfusionAlerts(items, wardId);
        buildAssignAlerts(items, wardId);
        buildHandoverAlerts(items, wardId);

        applyAckStates(items);

        Map<String, Object> counts = new LinkedHashMap<>();
        counts.put("total", items.size());
        counts.put("open", countByStatus(items, "OPEN"));
        counts.put("notified", countByStatus(items, "NOTIFIED"));
        counts.put("acked", countByStatus(items, "ACKED"));
        counts.put("resolved", countByStatus(items, "RESOLVED"));
        counts.put("closedToday", countClosedToday(wardId));
        counts.put("closed", countClosedToday(wardId));
        counts.put("high", items.stream().filter(i -> "HIGH".equals(i.getLevel()) && !"CLOSED".equals(i.getStatus())).count());
        counts.put("autoCloseHours", autoCloseHours);

        List<AlertItemVO> filtered = new ArrayList<>();
        boolean wantAll = "ALL".equalsIgnoreCase(status);
        for (AlertItemVO item : items) {
            if (type != null && !type.isEmpty() && !"ALL".equalsIgnoreCase(type) && !type.equalsIgnoreCase(item.getType())) {
                continue;
            }
            if (wantAll) {
                // 全部：已关闭的也要列出来，便于回溯
                filtered.add(item);
                continue;
            }
            if (status != null && !status.isEmpty()) {
                if (!status.equalsIgnoreCase(item.getStatus())) {
                    continue;
                }
            } else if ("CLOSED".equals(item.getStatus())) {
                // 默认只看未关闭的
                continue;
            }
            filtered.add(item);
        }

        // 已关闭 / 全部：把业务数据已恢复、实时规则不再产出的历史告警用快照补出来，
        // 否则「关闭留痕」在最需要追溯的时候（数据修好、告警消失）反而查不到。
        if ("ALL".equalsIgnoreCase(status) || "CLOSED".equalsIgnoreCase(status)) {
            appendClosedHistory(filtered, wardId);
        }

        // 患者当前的责任护士：即便还没通知，也要让管理者看到「该通知谁」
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
        return jdbcTemplate.queryForList(
                "SELECT action, from_status, to_status, operator_name, operator_role, target_name, channel, note, create_time " +
                        "FROM alert_action_log WHERE alert_key = ? ORDER BY id ASC", key);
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
        jdbcTemplate.update(
                "INSERT INTO alert_ack (hospital_id, alert_key, alert_type, ref_id, patient_id, ward_id, level, status, " +
                        "assignee_id, assignee_name, notified_at, notify_count, snapshot) " +
                        "VALUES (?, ?, ?, ?, ?, ?, ?, 'NOTIFIED', ?, ?, ?, 1, ?) " +
                        "ON DUPLICATE KEY UPDATE status = IF(status = 'OPEN', 'NOTIFIED', status), " +
                        "assignee_id = VALUES(assignee_id), assignee_name = VALUES(assignee_name), " +
                        "notified_at = IFNULL(notified_at, VALUES(notified_at)), " +
                        "notify_count = notify_count + 1, " +
                        "snapshot = IFNULL(VALUES(snapshot), snapshot)",
                resolveHospitalId(alert.getPatientId()), key, alert.getType(), alert.getRefId(),
                alert.getPatientId(), alert.getWardId(), alert.getLevel(),
                target.id, target.name, now, snapshotOf(alert));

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
        writeLog(key, alert.getType(), "OPEN".equals(alert.getStatus()) ? "NOTIFY" : "REMIND",
                alert.getStatus(), first, currentUserName(), UserContext.getRole(),
                target.name, ch, "通知内容：" + alert.getTitle());
        log.info("告警已通知: key={} 接收人={} by={}", key, target.name, currentUserName());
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
        Long assigneeId = alert.getAssigneeId() == null ? userId : alert.getAssigneeId();
        String assigneeName = alert.getAssigneeId() == null ? currentUserName() : alert.getAssigneeName();
        LocalDateTime now = LocalDateTime.now();
        jdbcTemplate.update(
                "INSERT INTO alert_ack (hospital_id, alert_key, alert_type, ref_id, patient_id, ward_id, level, status, " +
                        "assignee_id, assignee_name, notified_at, accept_time, notify_count, snapshot) " +
                        "VALUES (?, ?, ?, ?, ?, ?, ?, 'ACKED', ?, ?, ?, ?, 0, ?) " +
                        "ON DUPLICATE KEY UPDATE status = 'ACKED', assignee_id = VALUES(assignee_id), " +
                        "assignee_name = VALUES(assignee_name), accept_time = VALUES(accept_time), " +
                        "notified_at = IFNULL(notified_at, VALUES(notified_at)), " +
                        "snapshot = IFNULL(VALUES(snapshot), snapshot)",
                resolveHospitalId(alert.getPatientId()), key, alert.getType(), alert.getRefId(),
                alert.getPatientId(), alert.getWardId(), alert.getLevel(),
                assigneeId, assigneeName, now, now, snapshotOf(alert));
        writeLog(key, alert.getType(), "ACCEPT", alert.getStatus(), "ACKED",
                currentUserName(), UserContext.getRole(), assigneeName, "APP", "责任护士已接单");
        log.info("告警已接单: key={} by={}", key, assigneeName);
    }

    /**
     * 责任护士上报「已处理」：进入待复核，超过 autoCloseHours 未复核由定时任务自动关闭。
     * 这一步替代了原来的「认领」，处置人始终是责任护士。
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
        jdbcTemplate.update(
                "INSERT INTO alert_ack (hospital_id, alert_key, alert_type, ref_id, patient_id, ward_id, level, status, " +
                        "assignee_id, assignee_name, resolve_time, auto_close_at, note, snapshot) " +
                        "VALUES (?, ?, ?, ?, ?, ?, ?, 'RESOLVED', ?, ?, ?, ?, ?, ?) " +
                        "ON DUPLICATE KEY UPDATE status = 'RESOLVED', " +
                        "resolve_time = VALUES(resolve_time), auto_close_at = VALUES(auto_close_at), " +
                        "note = VALUES(note), assignee_name = IFNULL(assignee_name, VALUES(assignee_name)), " +
                        "snapshot = IFNULL(VALUES(snapshot), snapshot)",
                resolveHospitalId(alert.getPatientId()), key, alert.getType(), alert.getRefId(),
                alert.getPatientId(), alert.getWardId(), alert.getLevel(),
                alert.getAssigneeId() == null ? UserContext.getUserId() : alert.getAssigneeId(),
                alert.getAssigneeName() == null ? currentUserName() : alert.getAssigneeName(),
                now, autoCloseAt, text, snapshotOf(alert));
        writeLog(key, alert.getType(), "RESOLVE", alert.getStatus(), "RESOLVED",
                currentUserName(), UserContext.getRole(), alert.getAssigneeName(), "APP",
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
            // 业务条件已消失、告警不再产出时仍允许补关，仅保留最小记录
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
        jdbcTemplate.update(
                "INSERT INTO alert_ack (hospital_id, alert_key, alert_type, ref_id, patient_id, ward_id, level, status, " +
                        "owner_id, owner_name, close_time, note, close_mode, close_reason, close_note, close_measures, " +
                        "bedside_verified, closer_id, closer_name, closer_role, snapshot) " +
                        "VALUES (?, ?, ?, ?, ?, ?, ?, 'CLOSED', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) " +
                        "ON DUPLICATE KEY UPDATE status = 'CLOSED', close_time = VALUES(close_time), " +
                        "close_mode = VALUES(close_mode), close_reason = VALUES(close_reason), " +
                        "close_note = VALUES(close_note), close_measures = VALUES(close_measures), " +
                        "bedside_verified = VALUES(bedside_verified), closer_id = VALUES(closer_id), " +
                        "closer_name = VALUES(closer_name), closer_role = VALUES(closer_role), " +
                        "auto_close_at = NULL, snapshot = IFNULL(VALUES(snapshot), snapshot)",
                resolveHospitalId(alert.getPatientId()), key, alert.getType(), alert.getRefId(),
                alert.getPatientId(), alert.getWardId(), alert.getLevel(),
                userId, name, now, text,
                mode, reason == null ? "" : reason, text,
                measures == null ? "" : measures, Boolean.TRUE.equals(bedsideVerified) ? 1 : 0,
                userId, name, role, snapshotOf(alert));
        writeLog(key, alert.getType(), action, alert.getStatus(), "CLOSED",
                name, role, alert.getAssigneeName(), "BACKEND", actionLabel + "：" + text);
        log.info("告警已关闭: key={} mode={} by={}", key, mode, name);
    }

    /**
     * 自动关闭：责任护士已上报处理，超过约定时限护士长仍未复核。
     * 由定时任务调用，关闭方式记 AUTO，列表上与「手动复核」区分展示。
     *
     * @return 本次关闭条数
     */
    public int autoCloseExpired() {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT alert_key, alert_type FROM alert_ack " +
                        "WHERE status = 'RESOLVED' AND auto_close_at IS NOT NULL AND auto_close_at <= NOW() LIMIT 500");
        int closed = 0;
        for (Map<String, Object> row : rows) {
            String key = str(row.get("alert_key"));
            String text = "责任护士已上报处理，" + autoCloseHours + " 小时内未复核，系统自动关闭";
            int n = jdbcTemplate.update(
                    "UPDATE alert_ack SET status = 'CLOSED', close_time = NOW(), close_mode = 'AUTO', " +
                            "close_reason = 'RESOLVE_TIMEOUT', " +
                            "close_note = IF(IFNULL(close_note, '') = '', ?, CONCAT(close_note, '；', ?)), " +
                            "closer_id = NULL, closer_name = '系统', closer_role = 'SYSTEM', auto_close_at = NULL " +
                            "WHERE alert_key = ? AND status = 'RESOLVED'",
                    text, text, key);
            if (n > 0) {
                closed++;
                writeLog(key, str(row.get("alert_type")), "AUTO_CLOSE", "RESOLVED", "CLOSED",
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
        StringBuilder sql = new StringBuilder(
                "SELECT ds.patient_id, ds.ward_id, ds.record_date, ds.net_balance, ds.urine_output, " +
                        "ds.total_intake, ds.total_output, ds.update_time, p.patient_name, p.bed_no, w.ward_name " +
                        "FROM daily_summary ds JOIN patient p ON ds.patient_id = p.id " +
                        "LEFT JOIN ward w ON ds.ward_id = w.id " +
                        "WHERE ds.is_abnormal = 1 AND p.status = 1 AND p.is_deleted = 0 AND ds.record_date >= ? ");
        List<Object> args = new ArrayList<>();
        args.add(Date.valueOf(LocalDate.now().minusDays(1)));
        appendWard(sql, args, wardId, "ds.ward_id");
        appendHospital(sql, args, "p.hospital_id");

        for (Map<String, Object> row : jdbcTemplate.queryForList(sql.toString(), args.toArray())) {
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
        StringBuilder sql = new StringBuilder(
                "SELECT i.id, i.patient_id, i.ward_id, i.patient_name, i.bed_no, i.capacity, i.usage_type, " +
                        "i.estimated_end_time, w.ward_name " +
                        "FROM infusion_record i LEFT JOIN ward w ON i.ward_id = w.id " +
                        "WHERE i.status = 'INFUSING' AND i.is_deleted = 0 AND i.estimated_end_time <= ? ");
        List<Object> args = new ArrayList<>();
        args.add(Timestamp.valueOf(deadline));
        appendWard(sql, args, wardId, "i.ward_id");
        appendHospital(sql, args, "i.hospital_id");

        for (Map<String, Object> row : jdbcTemplate.queryForList(sql.toString(), args.toArray())) {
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
        StringBuilder sql = new StringBuilder(
                "SELECT p.id AS patient_id, p.ward_id, p.patient_name, p.bed_no, p.create_time, w.ward_name " +
                        "FROM patient p LEFT JOIN ward w ON p.ward_id = w.id " +
                        "LEFT JOIN nurse_patient_relation r ON r.patient_id = p.id " +
                        "WHERE p.status = 1 AND p.is_deleted = 0 AND r.id IS NULL ");
        List<Object> args = new ArrayList<>();
        appendWard(sql, args, wardId, "p.ward_id");
        appendHospital(sql, args, "p.hospital_id");

        for (Map<String, Object> row : jdbcTemplate.queryForList(sql.toString(), args.toArray())) {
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
        StringBuilder sql = new StringBuilder(
                "SELECT w.id AS ward_id, w.ward_name, h.id AS handover_id, h.status, " +
                        "(SELECT COUNT(*) FROM patient p WHERE p.ward_id = w.id AND p.status = 1 AND p.is_deleted = 0) AS patient_count " +
                        "FROM ward w LEFT JOIN shift_handover h ON h.ward_id = w.id AND h.shift_date = ? AND h.shift_type = 'NIGHT' " +
                        "WHERE w.status = 1 ");
        List<Object> args = new ArrayList<>();
        args.add(Date.valueOf(today));
        if (wardId != null) {
            sql.append(" AND w.id = ? ");
            args.add(wardId);
        }
        appendHospital(sql, args, "w.hospital_id");

        for (Map<String, Object> row : jdbcTemplate.queryForList(sql.toString(), args.toArray())) {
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
        Map<String, Map<String, Object>> ackMap = new LinkedHashMap<>();
        for (int start = 0; start < keys.size(); start += 500) {
            List<String> chunk = keys.subList(start, Math.min(start + 500, keys.size()));
            String placeholders = String.join(",", Collections.nCopies(chunk.size(), "?"));
            List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                    "SELECT alert_key, status, owner_name, ack_time, close_time, note, assignee_id, assignee_name, " +
                            "notified_at, accept_time, resolve_time, auto_close_at, close_mode, close_reason, " +
                            "close_note, close_measures, bedside_verified, closer_name, closer_role " +
                            "FROM alert_ack WHERE alert_key IN (" + placeholders + ")",
                    chunk.toArray());
            for (Map<String, Object> row : rows) {
                ackMap.put(str(row.get("alert_key")), row);
            }
        }
        for (AlertItemVO item : items) {
            Map<String, Object> ack = ackMap.get(item.getKey());
            if (ack == null) {
                item.setStatus("OPEN");
                item.setStatusLabel("待通知");
                continue;
            }
            String status = str(ack.get("status"));
            item.setStatus(status.isEmpty() ? "OPEN" : status);
            item.setOwnerName(str(ack.get("owner_name")));
            item.setAckTime(toLocalDateTime(ack.get("ack_time")));
            item.setCloseTime(toLocalDateTime(ack.get("close_time")));
            item.setNote(str(ack.get("note")));

            item.setAssigneeId(toLong(ack.get("assignee_id")));
            item.setAssigneeName(str(ack.get("assignee_name")));
            item.setNotifiedAt(toLocalDateTime(ack.get("notified_at")));
            item.setAcceptTime(toLocalDateTime(ack.get("accept_time")));
            item.setResolveTime(toLocalDateTime(ack.get("resolve_time")));
            item.setAutoCloseAt(toLocalDateTime(ack.get("auto_close_at")));
            item.setCloseMode(str(ack.get("close_mode")));
            item.setCloseModeLabel(closeModeLabel(item.getCloseMode()));
            item.setCloseReason(str(ack.get("close_reason")));
            item.setCloseNote(str(ack.get("close_note")));
            item.setCloseMeasures(str(ack.get("close_measures")));
            item.setBedsideVerified(toBoolean(ack.get("bedside_verified")));
            item.setCloserName(str(ack.get("closer_name")));
            item.setCloserRole(str(ack.get("closer_role")));
            item.setStatusLabel(statusLabel(item.getStatus()));
        }
    }

    /** 用快照还原已关闭、且实时规则不再产出的历史告警 */
    private void appendClosedHistory(List<AlertItemVO> filtered, Long wardId) {
        StringBuilder sql = new StringBuilder(
                "SELECT * FROM alert_ack WHERE status = 'CLOSED' AND close_time >= ? ");
        List<Object> args = new ArrayList<>();
        args.add(Timestamp.valueOf(LocalDate.now().minusDays(Math.max(historyDays, 1)).atStartOfDay()));
        appendWard(sql, args, wardId, "ward_id");
        appendHospital(sql, args, "hospital_id");
        sql.append(" ORDER BY close_time DESC LIMIT 300");

        List<String> exists = new ArrayList<>();
        for (AlertItemVO item : filtered) {
            exists.add(item.getKey());
        }
        for (Map<String, Object> row : jdbcTemplate.queryForList(sql.toString(), args.toArray())) {
            String key = str(row.get("alert_key"));
            if (key.isEmpty() || exists.contains(key)) {
                continue;
            }
            AlertItemVO item = restore(key, str(row.get("snapshot")));
            if (item == null) {
                continue;
            }
            item.setArchived(true);
            item.setStatus("CLOSED");
            item.setStatusLabel("已关闭");
            item.setCloseTime(toLocalDateTime(row.get("close_time")));
            item.setCloseMode(str(row.get("close_mode")));
            item.setCloseModeLabel(closeModeLabel(item.getCloseMode()));
            item.setCloseReason(str(row.get("close_reason")));
            item.setCloseNote(str(row.get("close_note")));
            item.setCloseMeasures(str(row.get("close_measures")));
            item.setBedsideVerified(toBoolean(row.get("bedside_verified")));
            item.setCloserName(str(row.get("closer_name")));
            item.setCloserRole(str(row.get("closer_role")));
            item.setAssigneeName(str(row.get("assignee_name")));
            item.setAssigneeId(toLong(row.get("assignee_id")));
            item.setResolveTime(toLocalDateTime(row.get("resolve_time")));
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
            jdbcTemplate.update(
                    "INSERT INTO alert_action_log (hospital_id, alert_key, alert_type, action, from_status, to_status, " +
                            "operator_id, operator_name, operator_role, target_name, channel, note) " +
                            "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    TenantContext.getHospitalId() == null ? 1L : TenantContext.getHospitalId(),
                    key, type, action, from, to,
                    "SYSTEM".equals(role) ? null : UserContext.getUserId(),
                    operatorName, role, targetName, channel,
                    note == null || note.length() <= 500 ? note : note.substring(0, 500));
        } catch (Exception e) {
            // 流水写失败不影响主流程，但必须能在日志里查到
            log.error("告警处置流水写入失败 key={} action={}: {}", key, action, e.getMessage());
        }
    }

    /** 责任护士：优先显式指定，否则取该患者的分配关系 */
    private NurseTarget resolveAssignee(AlertItemVO alert, Long assigneeId) {
        if (assigneeId != null) {
            try {
                Map<String, Object> row = jdbcTemplate.queryForMap(
                        "SELECT id, real_name FROM nurse WHERE id = ?", assigneeId);
                NurseTarget t = new NurseTarget();
                t.id = toLong(row.get("id"));
                t.name = str(row.get("real_name"));
                return t.name.isEmpty() ? null : t;
            } catch (Exception e) {
                return null;
            }
        }
        if (alert.getPatientId() == null) {
            return null;
        }
        try {
            Map<String, Object> row = jdbcTemplate.queryForMap(
                    "SELECT n.id, n.real_name FROM nurse_patient_relation r JOIN nurse n ON n.id = r.nurse_id " +
                            "WHERE r.patient_id = ? ORDER BY r.id DESC LIMIT 1", alert.getPatientId());
            NurseTarget t = new NurseTarget();
            t.id = toLong(row.get("id"));
            t.name = str(row.get("real_name"));
            return t.name.isEmpty() ? null : t;
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 批量补齐患者当前的责任护士。
     * 责任护士是「患者-护士分配关系」的事实，不依赖是否已通知；
     * 未通知时也要展示，否则管理者看不出该通知谁。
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
            String placeholders = String.join(",", Collections.nCopies(chunk.size(), "?"));
            List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                    "SELECT r.patient_id, n.id, n.real_name FROM nurse_patient_relation r " +
                            "JOIN nurse n ON n.id = r.nurse_id " +
                            "WHERE r.patient_id IN (" + placeholders + ") ORDER BY r.id DESC",
                    chunk.toArray());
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

    private long countClosedToday(Long wardId) {        StringBuilder sql = new StringBuilder(
                "SELECT COUNT(*) FROM alert_ack WHERE status = 'CLOSED' AND close_time >= ? ");
        List<Object> args = new ArrayList<>();
        args.add(Timestamp.valueOf(LocalDate.now().atStartOfDay()));
        appendWard(sql, args, wardId, "ward_id");
        appendHospital(sql, args, "hospital_id");
        try {
            Long n = jdbcTemplate.queryForObject(sql.toString(), Long.class, args.toArray());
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

    private static Boolean toBoolean(Object o) {
        if (o == null) return null;
        if (o instanceof Boolean) return (Boolean) o;
        return "1".equals(String.valueOf(o)) || "true".equalsIgnoreCase(String.valueOf(o));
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
                return jdbcTemplate.queryForObject("SELECT hospital_id FROM patient WHERE id = ?", Long.class, patientId);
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
                return jdbcTemplate.queryForObject("SELECT real_name FROM sys_admin_user WHERE id = ?", String.class, userId);
            }
            return jdbcTemplate.queryForObject("SELECT real_name FROM nurse WHERE id = ?", String.class, userId);
        } catch (Exception e) {
            return "操作人#" + userId;
        }
    }

    private static void appendWard(StringBuilder sql, List<Object> args, Long wardId, String column) {
        if (wardId != null) {
            sql.append(" AND ").append(column).append(" = ? ");
            args.add(wardId);
        }
    }

    private static void appendHospital(StringBuilder sql, List<Object> args, String column) {
        Long hospitalId = TenantContext.getHospitalId();
        if (hospitalId != null) {
            sql.append(" AND ").append(column).append(" = ? ");
            args.add(hospitalId);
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
