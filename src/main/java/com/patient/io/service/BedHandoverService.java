package com.patient.io.service;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.patient.io.common.BusinessException;
import com.patient.io.common.TenantContext;
import com.patient.io.common.UserContext;
import com.patient.io.dto.BedHandoverDtos;
import com.patient.io.dto.HandoverSaveDTO;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Date;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 电子活页交班本服务：
 * 1. 按 1~38 床逐床呈现黑字底稿（自动继承 + 图5右侧12项导管/巡视）与红字重点/跨班滚存待办（含图5左侧7项关注项 + 在滴补液 + 出入量异常）
 * 2. 与图5《每日特殊交接班登记簿》实时联动，零重复录入
 * 3. 与排班表（6个真实班次 + 责1~责4）及交班工作台全闭环打通
 */
@Service
public class BedHandoverService {

    private static final Pattern NUM_PATTERN = Pattern.compile("(\\d+)");

    private static final List<String> QUICK_BASE_TAGS = Arrays.asList(
            "HBP(高血压)", "DM(糖尿病)", "ERCP术后", "胃肠镜术后", "胰腺炎",
            "消化道出血", "肝硬化腹水", "禁食", "流质饮食", "吸氧 O2", "心电监护", "病重", "病危"
    );

    private static final List<String> QUICK_RED_TAGS = Arrays.asList(
            "明行胃肠镜", "明行CT增强", "明行ERCP", "明行MRCP",
            "今晚19:00服聚乙二醇", "明晨03:00服聚乙二醇+二甲硅油", "明晨禁食早餐",
            "明晨复查血常规", "明晨复查血淀粉酶", "明晨复查电解质",
            "未解大便", "观察引流液颜色性状", "观察黑便/呕血", "明日拟出院", "高危防跌倒"
    );

    private static final String[][] PIPE_COLUMNS = {
            {"pipe_level1_json", "I级护理"},
            {"pipe_monitor_json", "心电监护"},
            {"pipe_maint_fluid_json", "维持液"},
            {"pipe_ivg_json", "IVG"},
            {"pipe_picc_json", "PICC"},
            {"pipe_cvc_json", "CVC"},
            {"pipe_port_json", "PORT输液港"},
            {"pipe_nasobiliary_json", "鼻胆管"},
            {"pipe_gastro_decomp_json", "胃肠减压"},
            {"pipe_catheter_json", "导尿管"},
            {"pipe_abdom_drain_json", "腹腔引流管"},
            {"pipe_other_json", "其他导管"}
    };

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ScheduleService scheduleService;

    @Autowired
    private ShiftHandoverService shiftHandoverService;

    /**
     * 获取整张电子活页交班本（含全病区速览、排班交接人、责任组、逐床黑红字与待办、图5实时聚合）
     */
    public Map<String, Object> getSheet(Long wardId, String dateStr, String shiftCode, Long dutyGroupId) {
        if (wardId == null) {
            throw new BusinessException("请选择病区");
        }
        LocalDate date = isBlank(dateStr) ? LocalDate.now() : parseDate(dateStr);
        String code = isBlank(shiftCode) ? "NIGHT" : shiftCode.trim().toUpperCase();

        // 1. 查询责任组 & 过滤区间
        List<Map<String, Object>> dutyGroups = scheduleService.listDutyGroups(wardId);
        int filterStart = -1;
        int filterEnd = -1;
        if (dutyGroupId != null) {
            for (Map<String, Object> g : dutyGroups) {
                if (dutyGroupId.equals(toLong(g.get("id")))) {
                    filterStart = toInt(g.get("bedStart"));
                    filterEnd = toInt(g.get("bedEnd"));
                    break;
                }
            }
        }

        // 2. 查询该病区所有在院患者（按床号数字升序）
        List<Map<String, Object>> patientRows = jdbcTemplate.queryForList(
                "SELECT id, bed_id, bed_no, patient_name, hospital_no, gender, age, " +
                        "nursing_level, need_io_record, drainage_tubes, admission_date, diagnosis, admission_type " +
                        "FROM patient WHERE ward_id = ? AND status = 1 AND is_deleted = 0",
                wardId);
        patientRows.sort(Comparator.comparingInt(r -> extractBedNum(String.valueOf(r.get("bed_no")))));

        // 3. 查询当天图5《每日特殊交接班登记簿》记录，按 patientId / bedNo 实时聚合
        Map<String, List<String>> specialBaseMap = new HashMap<>();   // 右侧12项导管/巡视 -> 黑字底稿
        Map<String, List<String>> specialAlertMap = new HashMap<>();  // 左侧7项关注项 -> 红字警示
        String specialCasesText = "";
        Long specialRecordId = null;

        List<Map<String, Object>> specialRows = jdbcTemplate.queryForList(
                "SELECT * FROM shift_handover_special WHERE ward_id = ? AND handover_date = ? ORDER BY id DESC LIMIT 1",
                wardId, Date.valueOf(date));
        if (!specialRows.isEmpty()) {
            Map<String, Object> sp = specialRows.get(0);
            specialRecordId = toLong(sp.get("id"));
            specialCasesText = sp.get("special_cases") == null ? "" : String.valueOf(sp.get("special_cases"));

            // 右侧 12 项导管/巡视
            for (String[] col : PIPE_COLUMNS) {
                JSONArray arr = parseArray(sp.get(col[0]));
                for (int i = 0; i < arr.size(); i++) {
                    JSONObject obj = arr.getJSONObject(i);
                    if (obj == null) continue;
                    String key = patientKey(obj.get("patientId"), obj.getString("bedNo"));
                    String extra = joinNonBlank(obj.getString("time"), obj.getString("drug"));
                    String tag = extra.isEmpty() ? col[1] : (col[1] + "(" + extra + ")");
                    specialBaseMap.computeIfAbsent(key, k -> new ArrayList<>()).add(tag);
                }
            }
            // 左侧 6 项结构化特殊关注
            collectSpecialAlert(sp.get("leave_hospital_json"), "请假", specialAlertMap, o -> "请假离院");
            collectSpecialAlert(sp.get("laxative_json"), "泻药", specialAlertMap,
                    o -> "泻药: " + joinNonBlank(o.getString("time"), o.getString("name")));
            collectSpecialAlert(sp.get("temperature_abnormal_json"), "体温", specialAlertMap,
                    o -> "体温 " + safeStr(o.get("val")) + "℃");
            collectSpecialAlert(sp.get("blood_sugar_json"), "血糖", specialAlertMap,
                    o -> "血糖 " + joinNonBlank(o.getString("type"), safeStr(o.get("val"))));
            collectSpecialAlert(sp.get("blood_pressure_json"), "血压", specialAlertMap,
                    o -> "血压 " + safeStr(o.get("val")) + " mmHg");
            collectSpecialAlert(sp.get("urine_volume_json"), "尿量", specialAlertMap,
                    o -> "尿量关注 " + safeStr(o.get("val")) + "ml");
        }

        // 4. 查询实时在滴补液
        List<Map<String, Object>> infusingRows = jdbcTemplate.queryForList(
                "SELECT patient_id, capacity, usage_type, estimated_end_time FROM infusion_record " +
                        "WHERE ward_id = ? AND status = 'INFUSING' AND is_deleted = 0",
                wardId);
        Map<Long, List<String>> infusingMap = new HashMap<>();
        for (Map<String, Object> inf : infusingRows) {
            Long pid = toLong(inf.get("patient_id"));
            String desc = "在滴 " + inf.get("capacity") + "ml(" + safeStr(inf.get("usage_type")) + ")";
            infusingMap.computeIfAbsent(pid, k -> new ArrayList<>()).add(desc);
        }

        // 5. 查询当日出入量异常汇总
        List<Map<String, Object>> abnRows = jdbcTemplate.queryForList(
                "SELECT patient_id, total_intake, total_output, net_balance FROM daily_summary " +
                        "WHERE ward_id = ? AND record_date = ? AND is_abnormal = 1",
                wardId, Date.valueOf(date));
        Map<Long, String> ioAbnormalMap = new HashMap<>();
        for (Map<String, Object> ab : abnRows) {
            ioAbnormalMap.put(toLong(ab.get("patient_id")),
                    "出入量预警(入" + ab.get("total_intake") + "/出" + ab.get("total_output") + "ml)");
        }

        // 6. 查询本病区所有生效中的逐床交班记录（BASE 全部生效 + TODO 全部未完成或当日已完成 + RED 当日生效）
        List<Map<String, Object>> noteRows = jdbcTemplate.queryForList(
                "SELECT id, patient_id, bed_no, note_type, content, is_star, shift_date, shift_code, " +
                        "status, done_by_name, done_time, source, created_by_name, create_time " +
                        "FROM ward_bed_handover_note " +
                        "WHERE ward_id = ? AND (" +
                        "  (note_type = 'BASE' AND status = 'ACTIVE') " +
                        "  OR (note_type = 'TODO' AND (status = 'ACTIVE' OR (status = 'DONE' AND shift_date = ?))) " +
                        "  OR (note_type = 'RED' AND shift_date = ? AND status = 'ACTIVE')" +
                        ") ORDER BY is_star DESC, id ASC",
                wardId, Date.valueOf(date), Date.valueOf(date));

        Map<Long, List<Map<String, Object>>> baseNoteMap = new HashMap<>();
        Map<Long, List<Map<String, Object>>> redNoteMap = new HashMap<>();
        Map<Long, List<Map<String, Object>>> todoNoteMap = new HashMap<>();
        for (Map<String, Object> n : noteRows) {
            Long pid = toLong(n.get("patient_id"));
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", n.get("id"));
            item.put("noteType", n.get("note_type"));
            item.put("content", n.get("content"));
            item.put("isStar", toInt(n.get("is_star")) == 1);
            item.put("shiftDate", n.get("shift_date") == null ? null : n.get("shift_date").toString());
            item.put("shiftCode", n.get("shift_code"));
            item.put("status", n.get("status"));
            item.put("doneByName", n.get("done_by_name"));
            item.put("doneTime", n.get("done_time"));
            item.put("createdByName", n.get("created_by_name"));
            item.put("createTime", n.get("create_time"));
            String nt = String.valueOf(n.get("note_type"));
            if ("BASE".equals(nt)) {
                baseNoteMap.computeIfAbsent(pid, k -> new ArrayList<>()).add(item);
            } else if ("TODO".equals(nt)) {
                todoNoteMap.computeIfAbsent(pid, k -> new ArrayList<>()).add(item);
            } else {
                redNoteMap.computeIfAbsent(pid, k -> new ArrayList<>()).add(item);
            }
        }

        // 7. 组装逐床交班行 + 全病区速览统计
        List<Map<String, Object>> beds = new ArrayList<>();
        List<String> newBeds = new ArrayList<>();
        List<String> level1Beds = new ArrayList<>();
        List<String> ioBeds = new ArrayList<>();
        List<String> infusingBeds = new ArrayList<>();
        List<String> starBeds = new ArrayList<>();
        int pendingTodoCount = 0;

        for (Map<String, Object> p : patientRows) {
            String bedNo = safeStr(p.get("bed_no"));
            int bedNum = extractBedNum(bedNo);
            if (filterStart > 0 && (bedNum < filterStart || bedNum > filterEnd)) {
                continue;
            }
            Long pid = toLong(p.get("id"));
            String pKey = patientKey(pid, bedNo);

            // 判断是否 New（入院日期在当日或前一日）
            boolean isNew = false;
            if (p.get("admission_date") != null) {
                LocalDate adm = LocalDate.parse(p.get("admission_date").toString());
                isNew = !adm.isBefore(date.minusDays(1));
            }
            String nursingLevel = safeStr(p.get("nursing_level"));
            boolean isHighNursing = "SPECIAL".equals(nursingLevel) || "LEVEL_1".equals(nursingLevel);
            boolean needIo = toInt(p.get("need_io_record")) == 1;

            // 合并黑字底稿标签（自动来源：护理级别、留置管路、图5右侧12项、记出入量）
            LinkedHashSet<String> autoBaseTags = new LinkedHashSet<>();
            if (isNew) autoBaseTags.add("New");
            if ("SPECIAL".equals(nursingLevel)) autoBaseTags.add("特级");
            else if ("LEVEL_1".equals(nursingLevel)) autoBaseTags.add("I级");
            else if ("LEVEL_2".equals(nursingLevel)) autoBaseTags.add("II级");
            if (needIo) autoBaseTags.add("记出入量");
            if ("EMERGENCY".equals(safeStr(p.get("admission_type")))) autoBaseTags.add("急诊");

            // 图5右侧12项同步到黑字底稿
            List<String> spBase = specialBaseMap.getOrDefault(pKey, Collections.emptyList());
            autoBaseTags.addAll(spBase);

            // 图5左侧7项 + 在滴补液 + 出入量异常 -> 红字警示
            List<String> autoRedAlerts = new ArrayList<>();
            autoRedAlerts.addAll(specialAlertMap.getOrDefault(pKey, Collections.emptyList()));
            autoRedAlerts.addAll(infusingMap.getOrDefault(pid, Collections.emptyList()));
            if (ioAbnormalMap.containsKey(pid)) {
                autoRedAlerts.add(ioAbnormalMap.get(pid));
            }

            List<Map<String, Object>> baseNotes = baseNoteMap.getOrDefault(pid, Collections.emptyList());
            List<Map<String, Object>> redNotes = redNoteMap.getOrDefault(pid, Collections.emptyList());
            List<Map<String, Object>> todos = todoNoteMap.getOrDefault(pid, Collections.emptyList());

            boolean hasStar = redNotes.stream().anyMatch(n -> Boolean.TRUE.equals(n.get("isStar")))
                    || todos.stream().anyMatch(n -> Boolean.TRUE.equals(n.get("isStar")) && "ACTIVE".equals(n.get("status")))
                    || baseNotes.stream().anyMatch(n -> Boolean.TRUE.equals(n.get("isStar")));
            long activeTodos = todos.stream().filter(t -> "ACTIVE".equals(t.get("status"))).count();
            pendingTodoCount += (int) activeTodos;

            boolean hasRedHighlight = hasStar || !autoRedAlerts.isEmpty() || !redNotes.isEmpty() || activeTodos > 0;

            if (isNew) newBeds.add(bedNo);
            if (isHighNursing) level1Beds.add(bedNo);
            if (needIo) ioBeds.add(bedNo);
            if (infusingMap.containsKey(pid)) infusingBeds.add(bedNo);
            if (hasStar) starBeds.add(bedNo);

            Map<String, Object> bedRow = new LinkedHashMap<>();
            bedRow.put("patientId", pid);
            bedRow.put("bedId", p.get("bed_id"));
            bedRow.put("bedNo", bedNo);
            bedRow.put("bedNum", bedNum);
            bedRow.put("hospitalNo", p.get("hospital_no"));
            bedRow.put("patientName", p.get("patient_name"));
            bedRow.put("gender", p.get("gender"));
            bedRow.put("age", p.get("age"));
            bedRow.put("diagnosis", p.get("diagnosis"));
            bedRow.put("nursingLevel", nursingLevel);
            bedRow.put("isNew", isNew);
            bedRow.put("needIoRecord", needIo);
            bedRow.put("hasStar", hasStar);
            bedRow.put("hasRedHighlight", hasRedHighlight);
            bedRow.put("autoBaseTags", new ArrayList<>(autoBaseTags));
            bedRow.put("baseNotes", baseNotes);
            bedRow.put("autoRedAlerts", autoRedAlerts);
            bedRow.put("redNotes", redNotes);
            bedRow.put("todos", todos);
            beds.add(bedRow);
        }

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("totalPatients", beds.size());
        summary.put("newBeds", newBeds);
        summary.put("level1Beds", level1Beds);
        summary.put("ioBeds", ioBeds);
        summary.put("infusingBeds", infusingBeds);
        summary.put("starBeds", starBeds);
        summary.put("pendingTodoCount", pendingTodoCount);
        summary.put("specialRecordId", specialRecordId);
        summary.put("specialCasesText", specialCasesText);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("wardId", wardId);
        result.put("date", date.toString());
        result.put("shiftCode", code);
        result.put("roster", scheduleService.getHandoverRoster(wardId, date.toString(), code));
        result.put("dutyGroups", dutyGroups);
        result.put("summary", summary);
        result.put("quickBaseTags", QUICK_BASE_TAGS);
        result.put("quickRedTags", QUICK_RED_TAGS);
        result.put("beds", beds);
        return result;
    }

    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> addNote(BedHandoverDtos.AddNote dto) {
        String noteType = dto.getNoteType().trim().toUpperCase();
        if (!"BASE".equals(noteType) && !"RED".equals(noteType) && !"TODO".equals(noteType)) {
            throw new BusinessException("不支持的记录类型：" + noteType);
        }
        List<Map<String, Object>> pRows = jdbcTemplate.queryForList(
                "SELECT id, hospital_id, ward_id, bed_id, bed_no FROM patient WHERE id = ?", dto.getPatientId());
        if (pRows.isEmpty()) {
            throw new BusinessException("病患档案不存在");
        }
        Map<String, Object> p = pRows.get(0);
        LocalDate date = isBlank(dto.getShiftDate()) ? LocalDate.now() : parseDate(dto.getShiftDate());
        Long hospitalId = p.get("hospital_id") != null ? toLong(p.get("hospital_id")) : TenantContext.getHospitalId();

        jdbcTemplate.update(
                "INSERT INTO ward_bed_handover_note " +
                        "(hospital_id, ward_id, patient_id, bed_id, bed_no, note_type, content, is_star, " +
                        "shift_date, shift_code, status, source, created_by, created_by_name) " +
                        "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'ACTIVE', 'MANUAL', ?, ?)",
                hospitalId == null ? 1L : hospitalId,
                dto.getWardId(),
                dto.getPatientId(),
                p.get("bed_id"),
                safeStr(p.get("bed_no")),
                noteType,
                dto.getContent().trim(),
                (dto.getIsStar() != null && dto.getIsStar() == 1) ? 1 : 0,
                Date.valueOf(date),
                isBlank(dto.getShiftCode()) ? null : dto.getShiftCode().trim().toUpperCase(),
                UserContext.getUserId(),
                currentOperatorName());

        Long newId = jdbcTemplate.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("id", newId);
        return res;
    }

    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> toggleDone(Long noteId) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT id, status FROM ward_bed_handover_note WHERE id = ?", noteId);
        if (rows.isEmpty()) {
            throw new BusinessException("记录不存在");
        }
        String cur = safeStr(rows.get(0).get("status"));
        String next = "DONE".equals(cur) ? "ACTIVE" : "DONE";
        if ("DONE".equals(next)) {
            jdbcTemplate.update(
                    "UPDATE ward_bed_handover_note SET status = 'DONE', done_by = ?, done_by_name = ?, done_time = ? WHERE id = ?",
                    UserContext.getUserId(), currentOperatorName(), java.sql.Timestamp.valueOf(LocalDateTime.now()), noteId);
        } else {
            jdbcTemplate.update(
                    "UPDATE ward_bed_handover_note SET status = 'ACTIVE', done_by = NULL, done_by_name = NULL, done_time = NULL WHERE id = ?",
                    noteId);
        }
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("id", noteId);
        res.put("status", next);
        return res;
    }

    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> toggleStar(Long noteId) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT id, is_star FROM ward_bed_handover_note WHERE id = ?", noteId);
        if (rows.isEmpty()) {
            throw new BusinessException("记录不存在");
        }
        int next = toInt(rows.get(0).get("is_star")) == 1 ? 0 : 1;
        jdbcTemplate.update("UPDATE ward_bed_handover_note SET is_star = ? WHERE id = ?", next, noteId);
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("id", noteId);
        res.put("isStar", next == 1);
        return res;
    }

    @Transactional(rollbackFor = Exception.class)
    public void deleteNote(Long noteId) {
        jdbcTemplate.update("DELETE FROM ward_bed_handover_note WHERE id = ?", noteId);
    }

    /**
     * 一键将当前电子活页交班本汇总为结构化文本，写入 shift_handover 交班单（供提交交班与小程序签字存档）
     */
    @SuppressWarnings("unchecked")
    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> generateReportToHandover(BedHandoverDtos.GenerateReport dto) {
        Map<String, Object> sheet = getSheet(dto.getWardId(), dto.getShiftDate(), dto.getShiftCode(), null);
        Map<String, Object> summary = (Map<String, Object>) sheet.get("summary");
        List<Map<String, Object>> beds = (List<Map<String, Object>>) sheet.get("beds");

        StringBuilder sb = new StringBuilder();
        sb.append("一、病区概况（").append(sheet.get("date")).append("）\n");
        sb.append("在院 ").append(summary.get("totalPatients")).append(" 人");
        List<String> newBeds = (List<String>) summary.get("newBeds");
        List<String> l1Beds = (List<String>) summary.get("level1Beds");
        List<String> ioBeds = (List<String>) summary.get("ioBeds");
        if (!newBeds.isEmpty()) sb.append("；新入：").append(String.join("、", newBeds));
        if (!l1Beds.isEmpty()) sb.append("；特/I级护理：").append(String.join("、", l1Beds));
        if (!ioBeds.isEmpty()) sb.append("；记出入量：").append(String.join("、", ioBeds));
        sb.append("；未完成待办：").append(summary.get("pendingTodoCount")).append(" 项。\n\n");

        sb.append("二、逐床交班重点\n");
        int shown = 0;
        for (Map<String, Object> b : beds) {
            List<String> autoBase = (List<String>) b.get("autoBaseTags");
            List<Map<String, Object>> baseNotes = (List<Map<String, Object>>) b.get("baseNotes");
            List<String> autoAlerts = (List<String>) b.get("autoRedAlerts");
            List<Map<String, Object>> redNotes = (List<Map<String, Object>>) b.get("redNotes");
            List<Map<String, Object>> todos = (List<Map<String, Object>>) b.get("todos");

            List<String> parts = new ArrayList<>();
            if (!isBlank(safeStr(b.get("diagnosis")))) parts.add(safeStr(b.get("diagnosis")));
            if (!autoBase.isEmpty()) parts.add(String.join("、", autoBase));
            for (Map<String, Object> n : baseNotes) parts.add(safeStr(n.get("content")));
            for (String a : autoAlerts) parts.add("【警示】" + a);
            for (Map<String, Object> n : redNotes) {
                parts.add((Boolean.TRUE.equals(n.get("isStar")) ? "★" : "【重点】") + safeStr(n.get("content")));
            }
            for (Map<String, Object> t : todos) {
                if ("ACTIVE".equals(t.get("status"))) {
                    parts.add("【待办】" + safeStr(t.get("content")));
                }
            }
            if (!parts.isEmpty()) {
                sb.append(Boolean.TRUE.equals(b.get("hasStar")) ? "★ " : "")
                        .append(b.get("bedNo")).append(" ").append(b.get("patientName"))
                        .append("：").append(String.join("；", parts)).append("\n");
                shown++;
            }
        }
        if (shown == 0) {
            sb.append("（暂无重点床位交班记录）\n");
        }
        String spCases = safeStr(summary.get("specialCasesText"));
        if (!isBlank(spCases)) {
            sb.append("\n三、特殊事项登记簿补充\n").append(spCases).append("\n");
        }

        String reportText = sb.toString();
        HandoverSaveDTO saveDTO = new HandoverSaveDTO();
        saveDTO.setWardId(dto.getWardId());
        saveDTO.setShiftDate(String.valueOf(sheet.get("date")));
        saveDTO.setShiftType(String.valueOf(sheet.get("shiftCode")));
        saveDTO.setReportText(reportText);
        shiftHandoverService.save(saveDTO);

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("reportText", reportText);
        res.put("bedCount", shown);
        return res;
    }

    private interface ObjFormatter {
        String format(JSONObject obj);
    }

    private void collectSpecialAlert(Object jsonObj, String prefix,
                                     Map<String, List<String>> map, ObjFormatter formatter) {
        JSONArray arr = parseArray(jsonObj);
        for (int i = 0; i < arr.size(); i++) {
            JSONObject o = arr.getJSONObject(i);
            if (o == null) continue;
            String key = patientKey(o.get("patientId"), o.getString("bedNo"));
            String txt = formatter.format(o);
            if (!isBlank(txt)) {
                map.computeIfAbsent(key, k -> new ArrayList<>()).add(txt);
            }
        }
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

    private static String patientKey(Object patientId, String bedNo) {
        if (patientId != null && !String.valueOf(patientId).trim().isEmpty()) {
            return "P_" + patientId;
        }
        return "B_" + extractBedNum(bedNo);
    }

    private static JSONArray parseArray(Object raw) {
        if (raw == null) return new JSONArray();
        String s = String.valueOf(raw).trim();
        if (s.isEmpty() || "null".equalsIgnoreCase(s)) return new JSONArray();
        try {
            JSONArray arr = JSON.parseArray(s);
            return arr == null ? new JSONArray() : arr;
        } catch (Exception e) {
            return new JSONArray();
        }
    }

    private static int extractBedNum(String bedNo) {
        if (bedNo == null) return 9999;
        Matcher m = NUM_PATTERN.matcher(bedNo);
        return m.find() ? Integer.parseInt(m.group(1)) : 9999;
    }

    private static LocalDate parseDate(String s) {
        try {
            return LocalDate.parse(s.trim());
        } catch (Exception e) {
            throw new BusinessException("日期格式应为 yyyy-MM-dd");
        }
    }

    private static String joinNonBlank(String a, String b) {
        String s1 = a == null ? "" : a.trim();
        String s2 = b == null ? "" : b.trim();
        if (!s1.isEmpty() && !s2.isEmpty()) return s1 + " " + s2;
        return !s1.isEmpty() ? s1 : s2;
    }

    private static boolean isBlank(String s) {
        return s == null || s.trim().isEmpty();
    }

    private static String safeStr(Object o) {
        return o == null ? "" : String.valueOf(o).trim();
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
