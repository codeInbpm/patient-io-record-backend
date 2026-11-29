package com.patient.io.service;

import com.alibaba.fastjson2.JSON;
import com.patient.io.common.BusinessException;
import com.patient.io.common.TenantContext;
import com.patient.io.common.UserContext;
import com.patient.io.dto.ScheduleDtos;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Date;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.TemporalAdjusters;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 护士排班、换班与责任组/床位/交班绑定服务。
 */
@Service
public class ScheduleService {

    private static final List<String> ROLE_ORDER = Arrays.asList(
            "RESPONSIBLE", "NIGHT_ROTATION", "PRIMARY_DUTY", "OTHER", "HEAD_NURSE", "CARE_WORKER"
    );

    private static final Pattern BED_NUM_PATTERN = Pattern.compile("(\\d+)");
    private static final Pattern RANGE_PATTERN = Pattern.compile("(\\d+)\\s*[-~至]\\s*(\\d+)");

    @Autowired
    private JdbcTemplate jdbcTemplate;

    public List<Map<String, Object>> listShiftDefinitions() {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT id, shift_code, shift_name, short_name, is_work_shift, need_handover, cross_day, " +
                        "time_desc, segments_json, color, sort_order " +
                        "FROM shift_definition WHERE status = 1 AND hospital_id = 0 ORDER BY sort_order, id");
        List<Map<String, Object>> list = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", r.get("id"));
            m.put("shiftCode", r.get("shift_code"));
            m.put("shiftName", r.get("shift_name"));
            m.put("shortName", r.get("short_name"));
            m.put("isWorkShift", toInt(r.get("is_work_shift")) == 1);
            m.put("needHandover", toInt(r.get("need_handover")) == 1);
            m.put("crossDay", toInt(r.get("cross_day")) == 1);
            m.put("timeDesc", r.get("time_desc"));
            m.put("segments", parseJsonList(String.valueOf(r.get("segments_json"))));
            m.put("color", r.get("color"));
            m.put("sortOrder", r.get("sort_order"));
            list.add(m);
        }
        return list;
    }

    public List<Map<String, Object>> listDutyGroups(Long wardId) {
        if (wardId == null) {
            return Collections.emptyList();
        }
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT id, ward_id, group_code, group_name, bed_start, bed_end, bed_range_desc, sort_order " +
                        "FROM ward_duty_group WHERE ward_id = ? AND status = 1 ORDER BY sort_order, id",
                wardId);
        List<Map<String, Object>> res = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", r.get("id"));
            m.put("wardId", r.get("ward_id"));
            m.put("groupCode", r.get("group_code"));
            m.put("groupName", r.get("group_name"));
            m.put("bedStart", r.get("bed_start"));
            m.put("bedEnd", r.get("bed_end"));
            m.put("bedRangeDesc", r.get("bed_range_desc"));
            m.put("sortOrder", r.get("sort_order"));
            res.add(m);
        }
        return res;
    }

    @Transactional(rollbackFor = Exception.class)
    public List<Map<String, Object>> saveDutyGroups(ScheduleDtos.SaveDutyGroups dto) {
        Long wardId = dto.getWardId();
        Long hospitalId = resolveHospitalId(wardId);
        jdbcTemplate.update("DELETE FROM ward_duty_group WHERE ward_id = ?", wardId);
        if (dto.getGroups() != null) {
            int idx = 1;
            for (ScheduleDtos.DutyGroupItem g : dto.getGroups()) {
                if (g.getBedStart() == null || g.getBedEnd() == null || g.getBedStart() > g.getBedEnd()) {
                    throw new BusinessException("责任组「" + g.getGroupName() + "」床号区间无效");
                }
                String desc = g.getBedStart() + "-" + g.getBedEnd();
                jdbcTemplate.update(
                        "INSERT INTO ward_duty_group (hospital_id, ward_id, group_code, group_name, bed_start, bed_end, bed_range_desc, sort_order, status) " +
                                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, 1)",
                        hospitalId == null ? 1L : hospitalId,
                        wardId,
                        g.getGroupCode().trim(),
                        g.getGroupName().trim(),
                        g.getBedStart(),
                        g.getBedEnd(),
                        desc,
                        g.getSortOrder() != null ? g.getSortOrder() : idx);
                idx++;
            }
        }
        return listDutyGroups(wardId);
    }

    /**
     * 获取整周排班矩阵（周一至周日）
     */
    public Map<String, Object> getWeekSchedule(Long wardId, String weekStartStr) {
        if (wardId == null) {
            throw new BusinessException("请选择病区");
        }
        LocalDate base = isBlank(weekStartStr) ? LocalDate.now() : parseDate(weekStartStr);
        LocalDate monday = base.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
        LocalDate sunday = monday.plusDays(6);

        List<Map<String, Object>> days = new ArrayList<>();
        String[] weekLabels = {"周一", "周二", "周三", "周四", "周五", "周六", "周日"};
        for (int i = 0; i < 7; i++) {
            LocalDate d = monday.plusDays(i);
            Map<String, Object> day = new LinkedHashMap<>();
            day.put("date", d.toString());
            day.put("weekLabel", weekLabels[i]);
            day.put("shortDate", String.format("%02d-%02d", d.getMonthValue(), d.getDayOfMonth()));
            day.put("isToday", d.equals(LocalDate.now()));
            day.put("isWeekend", i >= 5);
            days.add(day);
        }

        // 查询该病区全部在职医护人员
        List<Map<String, Object>> nurseRows = jdbcTemplate.queryForList(
                "SELECT id, job_number, real_name, role, nurse_level, work_years, phone " +
                        "FROM nurse WHERE ward_id = ? AND status = 1",
                wardId);
        nurseRows.sort((a, b) -> {
            int ra = roleRank(String.valueOf(a.get("role")));
            int rb = roleRank(String.valueOf(b.get("role")));
            if (ra != rb) return Integer.compare(ra, rb);
            return Long.compare(toLong(a.get("id")), toLong(b.get("id")));
        });

        // 查询本周所有排班记录
        List<Map<String, Object>> schedRows = jdbcTemplate.queryForList(
                "SELECT s.id, s.nurse_id, s.schedule_date, s.shift_code, s.duty_group_id, s.duty_group_name, " +
                        "s.bed_range, s.is_leader, s.is_backup, s.remark, " +
                        "d.shift_name, d.short_name, d.color, d.is_work_shift, d.time_desc " +
                        "FROM nurse_schedule s " +
                        "LEFT JOIN shift_definition d ON d.shift_code = s.shift_code AND d.hospital_id = 0 " +
                        "WHERE s.ward_id = ? AND s.schedule_date BETWEEN ? AND ?",
                wardId, Date.valueOf(monday), Date.valueOf(sunday));

        Map<String, Map<String, Object>> cellMap = new HashMap<>();
        for (Map<String, Object> s : schedRows) {
            String key = s.get("nurse_id") + "_" + s.get("schedule_date").toString();
            Map<String, Object> cell = new LinkedHashMap<>();
            cell.put("id", s.get("id"));
            cell.put("nurseId", s.get("nurse_id"));
            cell.put("scheduleDate", s.get("schedule_date").toString());
            cell.put("shiftCode", s.get("shift_code"));
            cell.put("shiftName", s.get("shift_name"));
            cell.put("shortName", s.get("short_name"));
            cell.put("color", s.get("color"));
            cell.put("isWorkShift", toInt(s.get("is_work_shift")) == 1);
            cell.put("timeDesc", s.get("time_desc"));
            cell.put("dutyGroupId", s.get("duty_group_id"));
            cell.put("dutyGroupName", s.get("duty_group_name"));
            cell.put("bedRange", s.get("bed_range"));
            cell.put("isLeader", toInt(s.get("is_leader")) == 1);
            cell.put("isBackup", toInt(s.get("is_backup")) == 1);
            cell.put("remark", s.get("remark"));
            cellMap.put(key, cell);
        }

        List<Map<String, Object>> rows = new ArrayList<>();
        for (Map<String, Object> n : nurseRows) {
            Long nid = toLong(n.get("id"));
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("nurseId", nid);
            row.put("jobNumber", n.get("job_number"));
            row.put("realName", n.get("real_name"));
            row.put("role", n.get("role"));
            row.put("nurseLevel", n.get("nurse_level"));
            row.put("workYears", n.get("work_years"));
            Map<String, Object> cells = new LinkedHashMap<>();
            int workDays = 0;
            int restDays = 0;
            for (int i = 0; i < 7; i++) {
                String dStr = monday.plusDays(i).toString();
                Map<String, Object> c = cellMap.get(nid + "_" + dStr);
                cells.put(dStr, c);
                if (c != null) {
                    if (Boolean.TRUE.equals(c.get("isWorkShift"))) {
                        workDays++;
                    } else {
                        restDays++;
                    }
                }
            }
            row.put("cells", cells);
            row.put("workDays", workDays);
            row.put("restDays", restDays);
            rows.add(row);
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("wardId", wardId);
        result.put("weekStart", monday.toString());
        result.put("weekEnd", sunday.toString());
        result.put("days", days);
        result.put("shifts", listShiftDefinitions());
        result.put("dutyGroups", listDutyGroups(wardId));
        result.put("rows", rows);
        return result;
    }

    @Transactional(rollbackFor = Exception.class)
    public void saveCell(ScheduleDtos.SaveCell dto) {
        LocalDate date = parseDate(dto.getScheduleDate());
        Long hospitalId = resolveHospitalId(dto.getWardId());
        String nurseName = queryNurseName(dto.getNurseId());

        Map<String, Object> existing = findCell(dto.getWardId(), dto.getNurseId(), date);
        String beforeShift = existing == null ? null : String.valueOf(existing.get("shift_code"));

        if (isBlank(dto.getShiftCode())) {
            if (existing != null) {
                jdbcTemplate.update("DELETE FROM nurse_schedule WHERE id = ?", existing.get("id"));
                writeSwapLog(hospitalId, dto.getWardId(), "EDIT",
                        dto.getNurseId(), nurseName, date, beforeShift, null,
                        null, null, null, null, null,
                        isBlank(dto.getReason()) ? "清除排班" : dto.getReason());
            }
            return;
        }

        String shiftCode = dto.getShiftCode().trim().toUpperCase();
        String dutyGroupName = null;
        String effectiveBedRange = isBlank(dto.getBedRange()) ? null : dto.getBedRange().trim();
        if (dto.getDutyGroupId() != null) {
            List<Map<String, Object>> gs = jdbcTemplate.queryForList(
                    "SELECT group_name, bed_range_desc FROM ward_duty_group WHERE id = ?", dto.getDutyGroupId());
            if (!gs.isEmpty()) {
                dutyGroupName = String.valueOf(gs.get(0).get("group_name"));
                if (effectiveBedRange == null) {
                    effectiveBedRange = String.valueOf(gs.get(0).get("bed_range_desc"));
                }
            }
        }

        Long opId = UserContext.getUserId();
        if (existing == null) {
            jdbcTemplate.update(
                    "INSERT INTO nurse_schedule (hospital_id, ward_id, nurse_id, schedule_date, shift_code, " +
                            "duty_group_id, duty_group_name, bed_range, is_leader, is_backup, remark, created_by, updated_by) " +
                            "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    hospitalId == null ? 1L : hospitalId,
                    dto.getWardId(), dto.getNurseId(), Date.valueOf(date), shiftCode,
                    dto.getDutyGroupId(), dutyGroupName, effectiveBedRange,
                    toFlag(dto.getIsLeader()), toFlag(dto.getIsBackup()),
                    isBlank(dto.getRemark()) ? null : dto.getRemark().trim(),
                    opId, opId);
        } else {
            jdbcTemplate.update(
                    "UPDATE nurse_schedule SET shift_code = ?, duty_group_id = ?, duty_group_name = ?, " +
                            "bed_range = ?, is_leader = ?, is_backup = ?, remark = ?, updated_by = ? WHERE id = ?",
                    shiftCode, dto.getDutyGroupId(), dutyGroupName, effectiveBedRange,
                    toFlag(dto.getIsLeader()), toFlag(dto.getIsBackup()),
                    isBlank(dto.getRemark()) ? null : dto.getRemark().trim(),
                    opId, existing.get("id"));
            if (!Objects.equals(beforeShift, shiftCode)) {
                writeSwapLog(hospitalId, dto.getWardId(), "EDIT",
                        dto.getNurseId(), nurseName, date, beforeShift, shiftCode,
                        null, null, null, null, null,
                        isBlank(dto.getReason()) ? "调整班次" : dto.getReason());
            }
        }
    }

    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> copyWeek(ScheduleDtos.CopyWeek dto) {
        LocalDate fromMon = parseDate(dto.getFromWeekStart()).with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
        LocalDate toMon = parseDate(dto.getToWeekStart()).with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
        if (fromMon.equals(toMon)) {
            throw new BusinessException("源周与目标周不能相同");
        }
        LocalDate fromSun = fromMon.plusDays(6);
        LocalDate toSun = toMon.plusDays(6);

        List<Map<String, Object>> srcRows = jdbcTemplate.queryForList(
                "SELECT hospital_id, ward_id, nurse_id, schedule_date, shift_code, duty_group_id, duty_group_name, " +
                        "bed_range, is_leader, is_backup, remark " +
                        "FROM nurse_schedule WHERE ward_id = ? AND schedule_date BETWEEN ? AND ?",
                dto.getWardId(), Date.valueOf(fromMon), Date.valueOf(fromSun));

        if (srcRows.isEmpty()) {
            throw new BusinessException("来源周（" + fromMon + "）暂无可复制的排班数据");
        }

        if (Boolean.TRUE.equals(dto.getOverwrite())) {
            jdbcTemplate.update(
                    "DELETE FROM nurse_schedule WHERE ward_id = ? AND schedule_date BETWEEN ? AND ?",
                    dto.getWardId(), Date.valueOf(toMon), Date.valueOf(toSun));
        }

        Long opId = UserContext.getUserId();
        int copied = 0;
        for (Map<String, Object> r : srcRows) {
            LocalDate srcDate = LocalDate.parse(r.get("schedule_date").toString());
            long offset = java.time.temporal.ChronoUnit.DAYS.between(fromMon, srcDate);
            LocalDate targetDate = toMon.plusDays(offset);

            int updated = jdbcTemplate.update(
                    "INSERT IGNORE INTO nurse_schedule (hospital_id, ward_id, nurse_id, schedule_date, shift_code, " +
                            "duty_group_id, duty_group_name, bed_range, is_leader, is_backup, remark, created_by, updated_by) " +
                            "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    r.get("hospital_id"), r.get("ward_id"), r.get("nurse_id"), Date.valueOf(targetDate),
                    r.get("shift_code"), r.get("duty_group_id"), r.get("duty_group_name"),
                    r.get("bed_range"), r.get("is_leader"), r.get("is_backup"), r.get("remark"),
                    opId, opId);
            if (updated > 0) {
                copied++;
            }
        }

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("copied", copied);
        res.put("fromWeekStart", fromMon.toString());
        res.put("toWeekStart", toMon.toString());
        return res;
    }

    /**
     * 换班（互换）或顶班（代班）
     */
    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> swapOrReplace(ScheduleDtos.SwapRequest dto) {
        if (dto.getFromNurseId().equals(dto.getToNurseId())
                && Objects.equals(dto.getFromDate(), isBlank(dto.getToDate()) ? dto.getFromDate() : dto.getToDate())) {
            throw new BusinessException("不能与同一人同一天换班");
        }
        String swapType = dto.getSwapType().trim().toUpperCase();
        LocalDate fromDate = parseDate(dto.getFromDate());
        LocalDate toDate = isBlank(dto.getToDate()) ? fromDate : parseDate(dto.getToDate());
        Long hospitalId = resolveHospitalId(dto.getWardId());
        Long opId = UserContext.getUserId();

        String fromName = queryNurseName(dto.getFromNurseId());
        String toName = queryNurseName(dto.getToNurseId());

        Map<String, Object> fromCell = findCell(dto.getWardId(), dto.getFromNurseId(), fromDate);
        Map<String, Object> toCell = findCell(dto.getWardId(), dto.getToNurseId(), toDate);

        if ("SWAP".equals(swapType)) {
            if (fromCell == null && toCell == null) {
                throw new BusinessException("两位医护在所选日期均未排班，无法互换");
            }
            String fBefore = fromCell == null ? null : String.valueOf(fromCell.get("shift_code"));
            String tBefore = toCell == null ? null : String.valueOf(toCell.get("shift_code"));

            // 先删掉原两条记录，再按互换后的归属写入
            if (fromCell != null) {
                jdbcTemplate.update("DELETE FROM nurse_schedule WHERE id = ?", fromCell.get("id"));
            }
            if (toCell != null) {
                jdbcTemplate.update("DELETE FROM nurse_schedule WHERE id = ?", toCell.get("id"));
            }
            if (toCell != null) {
                insertFromTemplate(hospitalId, dto.getWardId(), dto.getFromNurseId(), fromDate, toCell, opId);
            }
            if (fromCell != null) {
                insertFromTemplate(hospitalId, dto.getWardId(), dto.getToNurseId(), toDate, fromCell, opId);
            }
            writeSwapLog(hospitalId, dto.getWardId(), "SWAP",
                    dto.getFromNurseId(), fromName, fromDate, fBefore, tBefore,
                    dto.getToNurseId(), toName, toDate, tBefore, fBefore,
                    isBlank(dto.getReason()) ? "互换班次" : dto.getReason());
        } else if ("REPLACE".equals(swapType)) {
            if (fromCell == null) {
                throw new BusinessException(fromName + " 在 " + fromDate + " 尚未排班，无法安排顶班");
            }
            String fBefore = String.valueOf(fromCell.get("shift_code"));
            String tBefore = toCell == null ? null : String.valueOf(toCell.get("shift_code"));
            String afterShift = isBlank(dto.getFromAfterShift()) ? "REST" : dto.getFromAfterShift().trim().toUpperCase();

            // 目标护士接手原护士在 fromDate 的班次及责任组
            if (toCell != null) {
                jdbcTemplate.update("DELETE FROM nurse_schedule WHERE id = ?", toCell.get("id"));
            }
            insertFromTemplate(hospitalId, dto.getWardId(), dto.getToNurseId(), fromDate, fromCell, opId);

            // 原护士改为休/假（清空责任组）
            jdbcTemplate.update(
                    "UPDATE nurse_schedule SET shift_code = ?, duty_group_id = NULL, duty_group_name = NULL, " +
                            "bed_range = NULL, is_leader = 0, is_backup = 0, remark = ?, updated_by = ? WHERE id = ?",
                    afterShift, "由" + toName + "顶班", opId, fromCell.get("id"));

            writeSwapLog(hospitalId, dto.getWardId(), "REPLACE",
                    dto.getFromNurseId(), fromName, fromDate, fBefore, afterShift,
                    dto.getToNurseId(), toName, fromDate, tBefore, fBefore,
                    isBlank(dto.getReason()) ? (toName + " 顶班") : dto.getReason());
        } else {
            throw new BusinessException("不支持的换班类型：" + swapType);
        }

        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("swapType", swapType);
        resp.put("syncedBeds", false);
        if (Boolean.TRUE.equals(dto.getSyncBeds())
                && (fromDate.equals(LocalDate.now()) || toDate.equals(LocalDate.now()))) {
            ScheduleDtos.SyncBedsRequest syncReq = new ScheduleDtos.SyncBedsRequest();
            syncReq.setWardId(dto.getWardId());
            syncReq.setScheduleDate(LocalDate.now().toString());
            syncReq.setReplaceAll(true);
            resp.put("syncResult", syncScheduleToBeds(syncReq));
            resp.put("syncedBeds", true);
        }
        return resp;
    }

    public List<Map<String, Object>> listSwapLogs(Long wardId, Integer limit) {
        int lim = (limit == null || limit <= 0 || limit > 200) ? 50 : limit;
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT id, swap_type, from_nurse_name, from_date, from_shift_before, from_shift_after, " +
                        "to_nurse_name, to_date, to_shift_before, to_shift_after, reason, operator_name, create_time " +
                        "FROM nurse_schedule_swap_log WHERE ward_id = ? ORDER BY id DESC LIMIT ?",
                wardId, lim);
        List<Map<String, Object>> list = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", r.get("id"));
            m.put("swapType", r.get("swap_type"));
            m.put("fromNurseName", r.get("from_nurse_name"));
            m.put("fromDate", r.get("from_date") == null ? null : r.get("from_date").toString());
            m.put("fromShiftBefore", r.get("from_shift_before"));
            m.put("fromShiftAfter", r.get("from_shift_after"));
            m.put("toNurseName", r.get("to_nurse_name"));
            m.put("toDate", r.get("to_date") == null ? null : r.get("to_date").toString());
            m.put("toShiftBefore", r.get("to_shift_before"));
            m.put("toShiftAfter", r.get("to_shift_after"));
            m.put("reason", r.get("reason"));
            m.put("operatorName", r.get("operator_name"));
            m.put("createTime", r.get("create_time"));
            list.add(m);
        }
        return list;
    }

    /**
     * 一键按指定日期的排班责任组/床段同步绑定床位与在院患者
     */
    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> syncScheduleToBeds(ScheduleDtos.SyncBedsRequest dto) {
        Long wardId = dto.getWardId();
        LocalDate date = isBlank(dto.getScheduleDate()) ? LocalDate.now() : parseDate(dto.getScheduleDate());
        Long hospitalId = resolveHospitalId(wardId);

        List<Map<String, Object>> dutyRows = jdbcTemplate.queryForList(
                "SELECT s.nurse_id, s.shift_code, s.duty_group_id, s.duty_group_name, s.bed_range, " +
                        "g.bed_start, g.bed_end, d.is_work_shift " +
                        "FROM nurse_schedule s " +
                        "LEFT JOIN ward_duty_group g ON g.id = s.duty_group_id " +
                        "LEFT JOIN shift_definition d ON d.shift_code = s.shift_code AND d.hospital_id = 0 " +
                        "WHERE s.ward_id = ? AND s.schedule_date = ?",
                wardId, Date.valueOf(date));

        // 查该病区全部床位及当前在院患者
        List<Map<String, Object>> beds = jdbcTemplate.queryForList(
                "SELECT id, bed_no FROM bed WHERE ward_id = ? AND is_deleted = 0", wardId);
        Map<Integer, Long> bedNumToId = new HashMap<>();
        for (Map<String, Object> b : beds) {
            Integer num = extractBedNumber(String.valueOf(b.get("bed_no")));
            if (num != null) {
                bedNumToId.put(num, toLong(b.get("id")));
            }
        }

        List<Map<String, Object>> patients = jdbcTemplate.queryForList(
                "SELECT id, bed_id FROM patient WHERE ward_id = ? AND status = 1 AND is_deleted = 0", wardId);
        Map<Long, Long> bedToPatient = new HashMap<>();
        for (Map<String, Object> p : patients) {
            if (p.get("bed_id") != null) {
                bedToPatient.put(toLong(p.get("bed_id")), toLong(p.get("id")));
            }
        }

        boolean replaceAll = dto.getReplaceAll() == null || Boolean.TRUE.equals(dto.getReplaceAll());
        if (replaceAll) {
            jdbcTemplate.update("DELETE FROM nurse_patient_relation WHERE ward_id = ?", wardId);
        }

        Long assignBy = UserContext.getUserId() != null ? UserContext.getUserId() : 1L;
        int nurseCount = 0;
        int bedBoundCount = 0;
        int patientBoundCount = 0;

        for (Map<String, Object> r : dutyRows) {
            if (toInt(r.get("is_work_shift")) != 1) {
                continue;
            }
            int[] range = resolveRange(r.get("bed_range"), r.get("bed_start"), r.get("bed_end"));
            if (range == null) {
                continue;
            }
            Long nurseId = toLong(r.get("nurse_id"));
            boolean any = false;
            for (int num = range[0]; num <= range[1]; num++) {
                Long bedId = bedNumToId.get(num);
                if (bedId == null) {
                    continue;
                }
                Long patientId = bedToPatient.get(bedId);
                int rows = jdbcTemplate.update(
                        "INSERT INTO nurse_patient_relation (hospital_id, nurse_id, ward_id, patient_id, bed_id, assign_by) " +
                                "VALUES (?, ?, ?, ?, ?, ?) " +
                                "ON DUPLICATE KEY UPDATE patient_id = VALUES(patient_id), assign_by = VALUES(assign_by)",
                        hospitalId == null ? 1L : hospitalId, nurseId, wardId, patientId, bedId, assignBy);
                if (rows > 0) {
                    bedBoundCount++;
                    if (patientId != null) {
                        patientBoundCount++;
                    }
                    any = true;
                }
            }
            if (any) {
                nurseCount++;
            }
        }

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("scheduleDate", date.toString());
        res.put("nurseCount", nurseCount);
        res.put("bedBoundCount", bedBoundCount);
        res.put("patientBoundCount", patientBoundCount);
        return res;
    }

    /**
     * 交班工作台联动：按病区 + 日期 + 班次自动查询当班交班人 & 下一班接班人
     */
    public Map<String, Object> getHandoverRoster(Long wardId, String dateStr, String shiftCode) {
        LocalDate date = isBlank(dateStr) ? LocalDate.now() : parseDate(dateStr);
        String code = isBlank(shiftCode) ? "NIGHT" : shiftCode.trim().toUpperCase();

        List<Map<String, Object>> currentDuty = queryDutyNurses(wardId, date, Collections.singletonList(code));

        // 根据真实交接规则推导下一班接班日期与候选班次
        LocalDate nextDate;
        List<String> nextShifts;
        String handoverRule;
        switch (code) {
            case "DAY_7":
                nextDate = date;
                nextShifts = Arrays.asList("NIGHT", "SPLIT");
                handoverRule = "19:30 交接给当日夜班";
                break;
            case "NIGHT":
                nextDate = date.plusDays(1);
                nextShifts = Arrays.asList("DAY_7", "DAY", "MORNING");
                handoverRule = "次日 07:30 交接给次日日七班 / 日班 / 早班";
                break;
            case "DAY":
                nextDate = date;
                nextShifts = Arrays.asList("ELEVEN_7", "SPLIT", "NIGHT");
                handoverRule = "11:30 交接给十一七；17:00 交接给两头班 / 夜班";
                break;
            case "SPLIT":
                nextDate = date;
                nextShifts = Arrays.asList("NIGHT", "DAY_7", "DAY");
                handoverRule = "22:30 交接给夜班；次日 07:30 交接给次日日七班 / 日班";
                break;
            case "MORNING":
                nextDate = date;
                nextShifts = Arrays.asList("ELEVEN_7", "SPLIT");
                handoverRule = "15:30 交接给在岗中班 / 两头班";
                break;
            case "ELEVEN_7":
                nextDate = date;
                nextShifts = Arrays.asList("NIGHT", "SPLIT");
                handoverRule = "19:30 交接给当日夜班";
                break;
            default:
                nextDate = date;
                nextShifts = Collections.singletonList("NIGHT");
                handoverRule = "按排班交接";
                break;
        }
        List<Map<String, Object>> nextDuty = queryDutyNurses(wardId, nextDate, nextShifts);

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("wardId", wardId);
        res.put("date", date.toString());
        res.put("shiftCode", code);
        res.put("handoverRule", handoverRule);
        res.put("nextDate", nextDate.toString());
        res.put("currentDuty", currentDuty);
        res.put("nextDuty", nextDuty);
        return res;
    }

    private List<Map<String, Object>> queryDutyNurses(Long wardId, LocalDate date, List<String> shiftCodes) {
        if (wardId == null || shiftCodes.isEmpty()) {
            return Collections.emptyList();
        }
        String placeholders = String.join(",", Collections.nCopies(shiftCodes.size(), "?"));
        List<Object> args = new ArrayList<>();
        args.add(wardId);
        args.add(Date.valueOf(date));
        args.addAll(shiftCodes);
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT s.nurse_id, n.real_name, n.job_number, n.role, s.shift_code, d.shift_name, " +
                        "s.duty_group_name, s.bed_range, s.is_leader, s.remark " +
                        "FROM nurse_schedule s " +
                        "JOIN nurse n ON n.id = s.nurse_id " +
                        "LEFT JOIN shift_definition d ON d.shift_code = s.shift_code AND d.hospital_id = 0 " +
                        "WHERE s.ward_id = ? AND s.schedule_date = ? AND s.shift_code IN (" + placeholders + ") " +
                        "ORDER BY s.is_leader DESC, s.duty_group_id ASC, n.id ASC",
                args.toArray());
        List<Map<String, Object>> res = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("nurseId", r.get("nurse_id"));
            m.put("realName", r.get("real_name"));
            m.put("jobNumber", r.get("job_number"));
            m.put("role", r.get("role"));
            m.put("shiftCode", r.get("shift_code"));
            m.put("shiftName", r.get("shift_name"));
            m.put("dutyGroupName", r.get("duty_group_name"));
            m.put("bedRange", r.get("bed_range"));
            m.put("isLeader", toInt(r.get("is_leader")) == 1);
            m.put("remark", r.get("remark"));
            res.add(m);
        }
        return res;
    }

    private void insertFromTemplate(Long hospitalId, Long wardId, Long nurseId, LocalDate date,
                                    Map<String, Object> tpl, Long opId) {
        jdbcTemplate.update(
                "INSERT INTO nurse_schedule (hospital_id, ward_id, nurse_id, schedule_date, shift_code, " +
                        "duty_group_id, duty_group_name, bed_range, is_leader, is_backup, remark, created_by, updated_by) " +
                        "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                hospitalId == null ? 1L : hospitalId, wardId, nurseId, Date.valueOf(date),
                tpl.get("shift_code"), tpl.get("duty_group_id"), tpl.get("duty_group_name"),
                tpl.get("bed_range"), tpl.get("is_leader"), tpl.get("is_backup"), tpl.get("remark"),
                opId, opId);
    }

    private Map<String, Object> findCell(Long wardId, Long nurseId, LocalDate date) {
        List<Map<String, Object>> list = jdbcTemplate.queryForList(
                "SELECT * FROM nurse_schedule WHERE ward_id = ? AND nurse_id = ? AND schedule_date = ? LIMIT 1",
                wardId, nurseId, Date.valueOf(date));
        return list.isEmpty() ? null : list.get(0);
    }

    private void writeSwapLog(Long hospitalId, Long wardId, String swapType,
                              Long fromNurseId, String fromNurseName, LocalDate fromDate,
                              String fromBefore, String fromAfter,
                              Long toNurseId, String toNurseName, LocalDate toDate,
                              String toBefore, String toAfter, String reason) {
        jdbcTemplate.update(
                "INSERT INTO nurse_schedule_swap_log " +
                        "(hospital_id, ward_id, swap_type, from_nurse_id, from_nurse_name, from_date, " +
                        "from_shift_before, from_shift_after, to_nurse_id, to_nurse_name, to_date, " +
                        "to_shift_before, to_shift_after, reason, operator_id, operator_name) " +
                        "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                hospitalId == null ? 1L : hospitalId, wardId, swapType,
                fromNurseId, fromNurseName, Date.valueOf(fromDate), fromBefore, fromAfter,
                toNurseId, toNurseName, toDate == null ? null : Date.valueOf(toDate), toBefore, toAfter,
                reason, UserContext.getUserId(), currentOperatorName());
    }

    private String queryNurseName(Long nurseId) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList("SELECT real_name FROM nurse WHERE id = ?", nurseId);
        return rows.isEmpty() ? ("医护#" + nurseId) : String.valueOf(rows.get(0).get("real_name"));
    }

    private String currentOperatorName() {
        Long uid = UserContext.getUserId();
        String role = UserContext.getRole();
        if (uid == null) return "系统";
        try {
            if ("SUPER_ADMIN".equals(role) || "HOSPITAL_ADMIN".equals(role)) {
                return jdbcTemplate.queryForObject("SELECT real_name FROM sys_admin_user WHERE id = ?", String.class, uid);
            }
            return jdbcTemplate.queryForObject("SELECT real_name FROM nurse WHERE id = ?", String.class, uid);
        } catch (Exception e) {
            return "操作人#" + uid;
        }
    }

    private Long resolveHospitalId(Long wardId) {
        Long hid = TenantContext.getHospitalId();
        if (hid != null) return hid;
        try {
            return jdbcTemplate.queryForObject("SELECT hospital_id FROM ward WHERE id = ?", Long.class, wardId);
        } catch (Exception e) {
            return 1L;
        }
    }

    private static int roleRank(String role) {
        int idx = ROLE_ORDER.indexOf(role);
        return idx < 0 ? 99 : idx;
    }

    private static int[] resolveRange(Object bedRangeObj, Object bedStartObj, Object bedEndObj) {
        if (bedRangeObj != null && !String.valueOf(bedRangeObj).trim().isEmpty()) {
            Matcher m = RANGE_PATTERN.matcher(String.valueOf(bedRangeObj));
            if (m.find()) {
                int s = Integer.parseInt(m.group(1));
                int e = Integer.parseInt(m.group(2));
                if (s <= e) return new int[]{s, e};
            }
        }
        if (bedStartObj != null && bedEndObj != null) {
            int s = toInt(bedStartObj);
            int e = toInt(bedEndObj);
            if (s > 0 && s <= e) return new int[]{s, e};
        }
        return null;
    }

    private static Integer extractBedNumber(String bedNo) {
        if (bedNo == null) return null;
        Matcher m = BED_NUM_PATTERN.matcher(bedNo);
        return m.find() ? Integer.parseInt(m.group(1)) : null;
    }

    private static List<Object> parseJsonList(String json) {
        if (json == null || json.trim().isEmpty()) return Collections.emptyList();
        try {
            List<Object> parsed = JSON.parseArray(json, Object.class);
            return parsed == null ? Collections.emptyList() : parsed;
        } catch (Exception e) {
            return Collections.emptyList();
        }
    }

    private static LocalDate parseDate(String s) {
        try {
            return LocalDate.parse(s.trim());
        } catch (Exception e) {
            throw new BusinessException("日期格式应为 yyyy-MM-dd：" + s);
        }
    }

    private static boolean isBlank(String s) {
        return s == null || s.trim().isEmpty();
    }

    private static int toFlag(Integer v) {
        return (v != null && v == 1) ? 1 : 0;
    }

    private static int toInt(Object o) {
        if (o == null) return 0;
        if (o instanceof Number) return ((Number) o).intValue();
        try {
            return Integer.parseInt(String.valueOf(o));
        } catch (Exception e) {
            return 0;
        }
    }

    private static long toLong(Object o) {
        if (o == null) return 0L;
        if (o instanceof Number) return ((Number) o).longValue();
        return Long.parseLong(String.valueOf(o));
    }
}
