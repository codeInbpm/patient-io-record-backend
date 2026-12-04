package com.patient.io.service;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.patient.io.common.BusinessException;
import com.patient.io.common.TenantContext;
import com.patient.io.common.UserContext;
import com.patient.io.dto.BedHandoverDtos;
import com.patient.io.dto.HandoverSaveDTO;
import com.patient.io.entity.DailySummary;
import com.patient.io.entity.InfusionRecord;
import com.patient.io.entity.Nurse;
import com.patient.io.entity.Patient;
import com.patient.io.entity.ShiftHandoverSpecial;
import com.patient.io.entity.SysAdminUser;
import com.patient.io.entity.WardBedHandoverNote;
import com.patient.io.mapper.DailySummaryMapper;
import com.patient.io.mapper.InfusionRecordMapper;
import com.patient.io.mapper.NurseMapper;
import com.patient.io.mapper.PatientMapper;
import com.patient.io.mapper.ShiftHandoverSpecialMapper;
import com.patient.io.mapper.SysAdminUserMapper;
import com.patient.io.mapper.WardBedHandoverNoteMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;
import java.util.function.Function;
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

    private static class PipeField {
        final Function<ShiftHandoverSpecial, String> getter;
        final String label;

        PipeField(Function<ShiftHandoverSpecial, String> getter, String label) {
            this.getter = getter;
            this.label = label;
        }
    }

    private static final List<PipeField> PIPE_FIELDS = Arrays.asList(
            new PipeField(ShiftHandoverSpecial::getPipeLevel1Json, "I级护理"),
            new PipeField(ShiftHandoverSpecial::getPipeMonitorJson, "心电监护"),
            new PipeField(ShiftHandoverSpecial::getPipeMaintFluidJson, "维持液"),
            new PipeField(ShiftHandoverSpecial::getPipeIvgJson, "IVG"),
            new PipeField(ShiftHandoverSpecial::getPipePiccJson, "PICC"),
            new PipeField(ShiftHandoverSpecial::getPipeCvcJson, "CVC"),
            new PipeField(ShiftHandoverSpecial::getPipePortJson, "PORT输液港"),
            new PipeField(ShiftHandoverSpecial::getPipeNasobiliaryJson, "鼻胆管"),
            new PipeField(ShiftHandoverSpecial::getPipeGastroDecompJson, "胃肠减压"),
            new PipeField(ShiftHandoverSpecial::getPipeCatheterJson, "导尿管"),
            new PipeField(ShiftHandoverSpecial::getPipeAbdomDrainJson, "腹腔引流管"),
            new PipeField(ShiftHandoverSpecial::getPipeOtherJson, "其他导管")
    );

    @Autowired
    private PatientMapper patientMapper;

    @Autowired
    private ShiftHandoverSpecialMapper shiftHandoverSpecialMapper;

    @Autowired
    private InfusionRecordMapper infusionRecordMapper;

    @Autowired
    private DailySummaryMapper dailySummaryMapper;

    @Autowired
    private WardBedHandoverNoteMapper noteMapper;

    @Autowired
    private SysAdminUserMapper adminUserMapper;

    @Autowired
    private NurseMapper nurseMapper;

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
        List<Patient> patientRows = patientMapper.selectList(new LambdaQueryWrapper<Patient>()
                .eq(Patient::getWardId, wardId)
                .eq(Patient::getStatus, 1));
        patientRows.sort(Comparator.comparingInt(p -> extractBedNum(p.getBedNo())));

        // 3. 查询当天图5《每日特殊交接班登记簿》记录，按 patientId / bedNo 实时聚合
        Map<String, List<String>> specialBaseMap = new HashMap<>();   // 右侧12项导管/巡视 -> 黑字底稿
        Map<String, List<String>> specialAlertMap = new HashMap<>();  // 左侧7项关注项 -> 红字警示
        String specialCasesText = "";
        Long specialRecordId = null;

        ShiftHandoverSpecial sp = shiftHandoverSpecialMapper.selectOne(new LambdaQueryWrapper<ShiftHandoverSpecial>()
                .eq(ShiftHandoverSpecial::getWardId, wardId)
                .eq(ShiftHandoverSpecial::getHandoverDate, date)
                .orderByDesc(ShiftHandoverSpecial::getId)
                .last("LIMIT 1"));
        if (sp != null) {
            specialRecordId = sp.getId();
            specialCasesText = sp.getSpecialCases() == null ? "" : sp.getSpecialCases();

            // 右侧 12 项导管/巡视
            for (PipeField field : PIPE_FIELDS) {
                JSONArray arr = parseArray(field.getter.apply(sp));
                for (int i = 0; i < arr.size(); i++) {
                    JSONObject obj = arr.getJSONObject(i);
                    if (obj == null) continue;
                    String key = patientKey(obj.get("patientId"), obj.getString("bedNo"));
                    String extra = joinNonBlank(obj.getString("time"), obj.getString("drug"));
                    String tag = extra.isEmpty() ? field.label : (field.label + "(" + extra + ")");
                    specialBaseMap.computeIfAbsent(key, k -> new ArrayList<>()).add(tag);
                }
            }
            // 左侧 6 项结构化特殊关注
            collectSpecialAlert(sp.getLeaveHospitalJson(), "请假", specialAlertMap, o -> "请假离院");
            collectSpecialAlert(sp.getLaxativeJson(), "泻药", specialAlertMap,
                    o -> "泻药: " + joinNonBlank(o.getString("time"), o.getString("name")));
            collectSpecialAlert(sp.getTemperatureAbnormalJson(), "体温", specialAlertMap,
                    o -> "体温 " + safeStr(o.get("val")) + "℃");
            collectSpecialAlert(sp.getBloodSugarJson(), "血糖", specialAlertMap,
                    o -> "血糖 " + joinNonBlank(o.getString("type"), safeStr(o.get("val"))));
            collectSpecialAlert(sp.getBloodPressureJson(), "血压", specialAlertMap,
                    o -> "血压 " + safeStr(o.get("val")) + " mmHg");
            collectSpecialAlert(sp.getUrineVolumeJson(), "尿量", specialAlertMap,
                    o -> "尿量关注 " + safeStr(o.get("val")) + "ml");
        }

        // 4. 查询实时在滴补液
        List<InfusionRecord> infusingRows = infusionRecordMapper.selectList(new LambdaQueryWrapper<InfusionRecord>()
                .eq(InfusionRecord::getWardId, wardId)
                .eq(InfusionRecord::getStatus, "INFUSING"));
        Map<Long, List<String>> infusingMap = new HashMap<>();
        for (InfusionRecord inf : infusingRows) {
            Long pid = inf.getPatientId();
            String desc = "在滴 " + inf.getCapacity() + "ml(" + safeStr(inf.getUsageType()) + ")";
            infusingMap.computeIfAbsent(pid, k -> new ArrayList<>()).add(desc);
        }

        // 5. 查询当日出入量异常汇总
        List<DailySummary> abnRows = dailySummaryMapper.selectList(new LambdaQueryWrapper<DailySummary>()
                .eq(DailySummary::getWardId, wardId)
                .eq(DailySummary::getRecordDate, date)
                .eq(DailySummary::getIsAbnormal, 1));
        Map<Long, String> ioAbnormalMap = new HashMap<>();
        for (DailySummary ab : abnRows) {
            ioAbnormalMap.put(ab.getPatientId(),
                    "出入量预警(入" + ab.getTotalIntake() + "/出" + ab.getTotalOutput() + "ml)");
        }

        // 6. 查询本病区所有生效中的逐床交班记录（XML 承载复杂多分支条件）
        List<WardBedHandoverNote> noteRows = noteMapper.selectActiveNotesForSheet(wardId, date);
        if (noteRows == null) {
            noteRows = Collections.emptyList();
        }

        Map<Long, List<Map<String, Object>>> baseNoteMap = new HashMap<>();
        Map<Long, List<Map<String, Object>>> redNoteMap = new HashMap<>();
        Map<Long, List<Map<String, Object>>> todoNoteMap = new HashMap<>();
        for (WardBedHandoverNote n : noteRows) {
            Long pid = n.getPatientId();
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", n.getId());
            item.put("noteType", n.getNoteType());
            item.put("content", n.getContent());
            item.put("isStar", n.getIsStar() != null && n.getIsStar() == 1);
            item.put("shiftDate", n.getShiftDate() == null ? null : n.getShiftDate().toString());
            item.put("shiftCode", n.getShiftCode());
            item.put("status", n.getStatus());
            item.put("doneByName", n.getDoneByName());
            item.put("doneTime", n.getDoneTime());
            item.put("createdByName", n.getCreatedByName());
            item.put("createTime", n.getCreateTime());
            String nt = n.getNoteType();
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

        for (Patient p : patientRows) {
            String bedNo = safeStr(p.getBedNo());
            int bedNum = extractBedNum(bedNo);
            if (filterStart > 0 && (bedNum < filterStart || bedNum > filterEnd)) {
                continue;
            }
            Long pid = p.getId();
            String pKey = patientKey(pid, bedNo);

            // 判断是否 New（入院日期在当日或前一日）
            boolean isNew = p.getAdmissionDate() != null && !p.getAdmissionDate().isBefore(date.minusDays(1));
            String nursingLevel = safeStr(p.getNursingLevel());
            boolean isHighNursing = "SPECIAL".equals(nursingLevel) || "LEVEL_1".equals(nursingLevel);
            boolean needIo = p.getNeedIoRecord() != null && p.getNeedIoRecord() == 1;

            // 合并黑字底稿标签（自动来源：护理级别、留置管路、图5右侧12项、记出入量）
            LinkedHashSet<String> autoBaseTags = new LinkedHashSet<>();
            if (isNew) autoBaseTags.add("New");
            if ("SPECIAL".equals(nursingLevel)) autoBaseTags.add("特级");
            else if ("LEVEL_1".equals(nursingLevel)) autoBaseTags.add("I级");
            else if ("LEVEL_2".equals(nursingLevel)) autoBaseTags.add("II级");
            if (needIo) autoBaseTags.add("记出入量");
            if ("EMERGENCY".equals(safeStr(p.getAdmissionType()))) autoBaseTags.add("急诊");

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
            bedRow.put("bedId", p.getBedId());
            bedRow.put("bedNo", bedNo);
            bedRow.put("bedNum", bedNum);
            bedRow.put("hospitalNo", p.getHospitalNo());
            bedRow.put("patientName", p.getPatientName());
            bedRow.put("gender", p.getGender());
            bedRow.put("age", p.getAge());
            bedRow.put("diagnosis", p.getDiagnosis());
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
        Patient p = patientMapper.selectById(dto.getPatientId());
        if (p == null) {
            throw new BusinessException("病患档案不存在");
        }
        LocalDate date = isBlank(dto.getShiftDate()) ? LocalDate.now() : parseDate(dto.getShiftDate());
        Long hospitalId = p.getHospitalId() != null ? p.getHospitalId() : TenantContext.getHospitalId();

        WardBedHandoverNote note = new WardBedHandoverNote();
        note.setHospitalId(hospitalId == null ? 1L : hospitalId);
        note.setWardId(dto.getWardId());
        note.setPatientId(dto.getPatientId());
        note.setBedId(p.getBedId());
        note.setBedNo(safeStr(p.getBedNo()));
        note.setNoteType(noteType);
        note.setContent(dto.getContent().trim());
        note.setIsStar((dto.getIsStar() != null && dto.getIsStar() == 1) ? 1 : 0);
        note.setShiftDate(date);
        note.setShiftCode(isBlank(dto.getShiftCode()) ? null : dto.getShiftCode().trim().toUpperCase());
        note.setStatus("ACTIVE");
        note.setSource("MANUAL");
        note.setCreatedBy(UserContext.getUserId());
        note.setCreatedByName(currentOperatorName());
        noteMapper.insert(note);

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("id", note.getId());
        return res;
    }

    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> toggleDone(Long noteId) {
        WardBedHandoverNote note = noteMapper.selectById(noteId);
        if (note == null) {
            throw new BusinessException("记录不存在");
        }
        String next = "DONE".equals(note.getStatus()) ? "ACTIVE" : "DONE";
        if ("DONE".equals(next)) {
            noteMapper.update(null, new LambdaUpdateWrapper<WardBedHandoverNote>()
                    .set(WardBedHandoverNote::getStatus, "DONE")
                    .set(WardBedHandoverNote::getDoneBy, UserContext.getUserId())
                    .set(WardBedHandoverNote::getDoneByName, currentOperatorName())
                    .set(WardBedHandoverNote::getDoneTime, LocalDateTime.now())
                    .eq(WardBedHandoverNote::getId, noteId));
        } else {
            noteMapper.update(null, new LambdaUpdateWrapper<WardBedHandoverNote>()
                    .set(WardBedHandoverNote::getStatus, "ACTIVE")
                    .set(WardBedHandoverNote::getDoneBy, null)
                    .set(WardBedHandoverNote::getDoneByName, null)
                    .set(WardBedHandoverNote::getDoneTime, null)
                    .eq(WardBedHandoverNote::getId, noteId));
        }
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("id", noteId);
        res.put("status", next);
        return res;
    }

    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> toggleStar(Long noteId) {
        WardBedHandoverNote note = noteMapper.selectById(noteId);
        if (note == null) {
            throw new BusinessException("记录不存在");
        }
        int next = (note.getIsStar() != null && note.getIsStar() == 1) ? 0 : 1;
        noteMapper.update(null, new LambdaUpdateWrapper<WardBedHandoverNote>()
                .set(WardBedHandoverNote::getIsStar, next)
                .eq(WardBedHandoverNote::getId, noteId));
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("id", noteId);
        res.put("isStar", next == 1);
        return res;
    }

    @Transactional(rollbackFor = Exception.class)
    public void deleteNote(Long noteId) {
        if (noteId == null) {
            throw new BusinessException("缺少记录ID");
        }
        int rows = noteMapper.deleteById(noteId);
        if (rows == 0) {
            // 兜底检查：若因历史数据 hospital_id 不一致导致默认租户删除未命中，核验存在后再安全物理删除
            boolean prevIgnore = TenantContext.isIgnoreTenant();
            try {
                TenantContext.setIgnoreTenant(true);
                WardBedHandoverNote existing = noteMapper.selectById(noteId);
                if (existing == null) {
                    return;
                }
                noteMapper.deleteById(noteId);
            } finally {
                TenantContext.setIgnoreTenant(prevIgnore);
            }
        }
    }

    /**
     * 仅根据电子活页交班本汇总报告文本（不写库，供多护士独立提交交班复用）
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> buildReportSummary(Long wardId, String shiftDate, String shiftCode) {
        Map<String, Object> sheet = getSheet(wardId, shiftDate, shiftCode, null);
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
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("date", String.valueOf(sheet.get("date")));
        res.put("shiftCode", String.valueOf(sheet.get("shiftCode")));
        res.put("reportText", sb.toString());
        res.put("bedCount", shown);
        return res;
    }

    public Map<String, Object> generateReportToHandover(BedHandoverDtos.GenerateReport dto) {
        Map<String, Object> built = buildReportSummary(dto.getWardId(), dto.getShiftDate(), dto.getShiftCode());
        HandoverSaveDTO saveDTO = new HandoverSaveDTO();
        saveDTO.setWardId(dto.getWardId());
        saveDTO.setShiftDate(String.valueOf(built.get("date")));
        saveDTO.setShiftType(String.valueOf(built.get("shiftCode")));
        saveDTO.setReportText(String.valueOf(built.get("reportText")));
        shiftHandoverService.save(saveDTO);

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("reportText", built.get("reportText"));
        res.put("bedCount", built.get("bedCount"));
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
                SysAdminUser admin = adminUserMapper.selectById(uid);
                return admin == null ? null : admin.getRealName();
            }
            Nurse nurse = nurseMapper.selectById(uid);
            return nurse == null ? null : nurse.getRealName();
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
