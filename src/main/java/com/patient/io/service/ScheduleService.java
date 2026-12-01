package com.patient.io.service;

import com.alibaba.fastjson2.JSON;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.patient.io.common.BusinessException;
import com.patient.io.common.TenantContext;
import com.patient.io.common.UserContext;
import com.patient.io.dto.ScheduleDtos;
import com.patient.io.entity.Bed;
import com.patient.io.entity.Nurse;
import com.patient.io.entity.NursePatientRelation;
import com.patient.io.entity.NurseSchedule;
import com.patient.io.entity.NurseScheduleSwapLog;
import com.patient.io.entity.Patient;
import com.patient.io.entity.ShiftDefinition;
import com.patient.io.entity.SysAdminUser;
import com.patient.io.entity.SysUser;
import com.patient.io.entity.Ward;
import com.patient.io.entity.WardDutyGroup;
import com.patient.io.mapper.BedMapper;
import com.patient.io.mapper.NurseMapper;
import com.patient.io.mapper.NursePatientRelationMapper;
import com.patient.io.mapper.NurseScheduleMapper;
import com.patient.io.mapper.NurseScheduleSwapLogMapper;
import com.patient.io.mapper.PatientMapper;
import com.patient.io.mapper.ShiftDefinitionMapper;
import com.patient.io.mapper.SysAdminUserMapper;
import com.patient.io.mapper.SysUserMapper;
import com.patient.io.mapper.WardDutyGroupMapper;
import com.patient.io.mapper.WardMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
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
    private ShiftDefinitionMapper shiftDefinitionMapper;

    @Autowired
    private WardDutyGroupMapper wardDutyGroupMapper;

    @Autowired
    private NurseScheduleMapper nurseScheduleMapper;

    @Autowired
    private NurseScheduleSwapLogMapper swapLogMapper;

    @Autowired
    private NurseMapper nurseMapper;

    @Autowired
    private BedMapper bedMapper;

    @Autowired
    private PatientMapper patientMapper;

    @Autowired
    private NursePatientRelationMapper relationMapper;

    @Autowired
    private WardMapper wardMapper;

    @Autowired
    private SysAdminUserMapper adminUserMapper;

    @Autowired(required = false)
    private SysUserMapper sysUserMapper;

    @Value("${schedule.remind.hours-before:3}")
    private int remindHoursBefore = 3;

    @Value("${schedule.remind.early-shift-prev-evening:21:00}")
    private String earlyShiftPrevEvening = "21:00";

    public List<Map<String, Object>> listShiftDefinitions() {
        List<ShiftDefinition> rows = shiftDefinitionMapper.selectList(new LambdaQueryWrapper<ShiftDefinition>()
                .eq(ShiftDefinition::getStatus, 1)
                .eq(ShiftDefinition::getHospitalId, 0L)
                .orderByAsc(ShiftDefinition::getSortOrder, ShiftDefinition::getId));
        List<Map<String, Object>> list = new ArrayList<>();
        for (ShiftDefinition r : rows) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", r.getId());
            m.put("shiftCode", r.getShiftCode());
            m.put("shiftName", r.getShiftName());
            m.put("shortName", r.getShortName());
            m.put("isWorkShift", r.getIsWorkShift() != null && r.getIsWorkShift() == 1);
            m.put("needHandover", r.getNeedHandover() != null && r.getNeedHandover() == 1);
            m.put("crossDay", r.getCrossDay() != null && r.getCrossDay() == 1);
            m.put("timeDesc", r.getTimeDesc());
            m.put("segments", parseJsonList(r.getSegmentsJson()));
            m.put("color", r.getColor());
            m.put("sortOrder", r.getSortOrder());
            list.add(m);
        }
        return list;
    }

    public List<Map<String, Object>> listDutyGroups(Long wardId) {
        if (wardId == null) {
            return Collections.emptyList();
        }
        List<WardDutyGroup> rows = wardDutyGroupMapper.selectList(new LambdaQueryWrapper<WardDutyGroup>()
                .eq(WardDutyGroup::getWardId, wardId)
                .eq(WardDutyGroup::getStatus, 1)
                .orderByAsc(WardDutyGroup::getSortOrder, WardDutyGroup::getId));
        List<Map<String, Object>> res = new ArrayList<>();
        for (WardDutyGroup r : rows) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", r.getId());
            m.put("wardId", r.getWardId());
            m.put("groupCode", r.getGroupCode());
            m.put("groupName", r.getGroupName());
            m.put("bedStart", r.getBedStart());
            m.put("bedEnd", r.getBedEnd());
            m.put("bedRangeDesc", r.getBedRangeDesc());
            m.put("sortOrder", r.getSortOrder());
            res.add(m);
        }
        return res;
    }

    @Transactional(rollbackFor = Exception.class)
    public List<Map<String, Object>> saveDutyGroups(ScheduleDtos.SaveDutyGroups dto) {
        Long wardId = dto.getWardId();
        Long hospitalId = resolveHospitalId(wardId);
        wardDutyGroupMapper.delete(new LambdaQueryWrapper<WardDutyGroup>()
                .eq(WardDutyGroup::getWardId, wardId));
        if (dto.getGroups() != null) {
            int idx = 1;
            for (ScheduleDtos.DutyGroupItem g : dto.getGroups()) {
                if (g.getBedStart() == null || g.getBedEnd() == null || g.getBedStart() > g.getBedEnd()) {
                    throw new BusinessException("责任组「" + g.getGroupName() + "」床号区间无效");
                }
                WardDutyGroup entity = new WardDutyGroup();
                entity.setHospitalId(hospitalId == null ? 1L : hospitalId);
                entity.setWardId(wardId);
                entity.setGroupCode(g.getGroupCode().trim());
                entity.setGroupName(g.getGroupName().trim());
                entity.setBedStart(g.getBedStart());
                entity.setBedEnd(g.getBedEnd());
                entity.setBedRangeDesc(g.getBedStart() + "-" + g.getBedEnd());
                entity.setSortOrder(g.getSortOrder() != null ? g.getSortOrder() : idx);
                entity.setStatus(1);
                wardDutyGroupMapper.insert(entity);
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
        List<Nurse> nurseRows = nurseMapper.selectList(new LambdaQueryWrapper<Nurse>()
                .eq(Nurse::getWardId, wardId)
                .eq(Nurse::getStatus, 1));
        nurseRows.sort((a, b) -> {
            int ra = roleRank(a.getRole());
            int rb = roleRank(b.getRole());
            if (ra != rb) return Integer.compare(ra, rb);
            return Long.compare(a.getId(), b.getId());
        });

        // 查询本周所有排班记录（XML 联表 shift_definition）
        List<Map<String, Object>> schedRows = nurseScheduleMapper.selectWeekScheduleCells(wardId, monday, sunday);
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
        for (Nurse n : nurseRows) {
            Long nid = n.getId();
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("nurseId", nid);
            row.put("jobNumber", n.getJobNumber());
            row.put("realName", n.getRealName());
            row.put("role", n.getRole());
            row.put("nurseLevel", n.getNurseLevel());
            row.put("workYears", n.getWorkYears());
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

        NurseSchedule existing = findCell(dto.getWardId(), dto.getNurseId(), date);
        String beforeShift = existing == null ? null : existing.getShiftCode();

        if (isBlank(dto.getShiftCode())) {
            if (existing != null) {
                nurseScheduleMapper.deleteById(existing.getId());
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
            WardDutyGroup group = wardDutyGroupMapper.selectById(dto.getDutyGroupId());
            if (group != null) {
                dutyGroupName = group.getGroupName();
                if (effectiveBedRange == null) {
                    effectiveBedRange = group.getBedRangeDesc();
                }
            }
        }

        Long opId = UserContext.getUserId();
        String remark = isBlank(dto.getRemark()) ? null : dto.getRemark().trim();
        if (existing == null) {
            NurseSchedule entity = new NurseSchedule();
            entity.setHospitalId(hospitalId == null ? 1L : hospitalId);
            entity.setWardId(dto.getWardId());
            entity.setNurseId(dto.getNurseId());
            entity.setScheduleDate(date);
            entity.setShiftCode(shiftCode);
            entity.setDutyGroupId(dto.getDutyGroupId());
            entity.setDutyGroupName(dutyGroupName);
            entity.setBedRange(effectiveBedRange);
            entity.setIsLeader(toFlag(dto.getIsLeader()));
            entity.setIsBackup(toFlag(dto.getIsBackup()));
            entity.setRemark(remark);
            entity.setCreatedBy(opId);
            entity.setUpdatedBy(opId);
            nurseScheduleMapper.insert(entity);
        } else {
            nurseScheduleMapper.update(null, new LambdaUpdateWrapper<NurseSchedule>()
                    .set(NurseSchedule::getShiftCode, shiftCode)
                    .set(NurseSchedule::getDutyGroupId, dto.getDutyGroupId())
                    .set(NurseSchedule::getDutyGroupName, dutyGroupName)
                    .set(NurseSchedule::getBedRange, effectiveBedRange)
                    .set(NurseSchedule::getIsLeader, toFlag(dto.getIsLeader()))
                    .set(NurseSchedule::getIsBackup, toFlag(dto.getIsBackup()))
                    .set(NurseSchedule::getRemark, remark)
                    .set(NurseSchedule::getUpdatedBy, opId)
                    .eq(NurseSchedule::getId, existing.getId()));
            if (!Objects.equals(beforeShift, shiftCode)) {
                writeSwapLog(hospitalId, dto.getWardId(), "EDIT",
                        dto.getNurseId(), nurseName, date, beforeShift, shiftCode,
                        null, null, null, null, null,
                        isBlank(dto.getReason()) ? "调整班次" : dto.getReason());
            }
        }
        // 若修改的是今日排班，自动同步责任护士到床位与在院患者，避免手工再点一次同步
        if (LocalDate.now().equals(date)) {
            ScheduleDtos.SyncBedsRequest syncReq = new ScheduleDtos.SyncBedsRequest();
            syncReq.setWardId(dto.getWardId());
            syncReq.setScheduleDate(date.toString());
            syncReq.setReplaceAll(true);
            syncScheduleToBeds(syncReq);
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

        List<NurseSchedule> srcRows = nurseScheduleMapper.selectList(new LambdaQueryWrapper<NurseSchedule>()
                .eq(NurseSchedule::getWardId, dto.getWardId())
                .between(NurseSchedule::getScheduleDate, fromMon, fromSun));

        if (srcRows.isEmpty()) {
            throw new BusinessException("来源周（" + fromMon + "）暂无可复制的排班数据");
        }

        if (Boolean.TRUE.equals(dto.getOverwrite())) {
            nurseScheduleMapper.delete(new LambdaQueryWrapper<NurseSchedule>()
                    .eq(NurseSchedule::getWardId, dto.getWardId())
                    .between(NurseSchedule::getScheduleDate, toMon, toSun));
        }

        Long opId = UserContext.getUserId();
        int copied = 0;
        for (NurseSchedule r : srcRows) {
            long offset = ChronoUnit.DAYS.between(fromMon, r.getScheduleDate());
            LocalDate targetDate = toMon.plusDays(offset);

            NurseSchedule copy = new NurseSchedule();
            copy.setHospitalId(r.getHospitalId());
            copy.setWardId(r.getWardId());
            copy.setNurseId(r.getNurseId());
            copy.setScheduleDate(targetDate);
            copy.setShiftCode(r.getShiftCode());
            copy.setDutyGroupId(r.getDutyGroupId());
            copy.setDutyGroupName(r.getDutyGroupName());
            copy.setBedRange(r.getBedRange());
            copy.setIsLeader(r.getIsLeader());
            copy.setIsBackup(r.getIsBackup());
            copy.setRemark(r.getRemark());
            copy.setCreatedBy(opId);
            copy.setUpdatedBy(opId);

            int updated = nurseScheduleMapper.insertIgnoreSchedule(copy);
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

        NurseSchedule fromCell = findCell(dto.getWardId(), dto.getFromNurseId(), fromDate);
        NurseSchedule toCell = findCell(dto.getWardId(), dto.getToNurseId(), toDate);

        if ("SWAP".equals(swapType)) {
            if (fromCell == null && toCell == null) {
                throw new BusinessException("两位医护在所选日期均未排班，无法互换");
            }
            String fBefore = fromCell == null ? null : fromCell.getShiftCode();
            String tBefore = toCell == null ? null : toCell.getShiftCode();

            if (fromCell != null) {
                nurseScheduleMapper.deleteById(fromCell.getId());
            }
            if (toCell != null) {
                nurseScheduleMapper.deleteById(toCell.getId());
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
            String fBefore = fromCell.getShiftCode();
            String tBefore = toCell == null ? null : toCell.getShiftCode();
            String afterShift = isBlank(dto.getFromAfterShift()) ? "REST" : dto.getFromAfterShift().trim().toUpperCase();

            if (toCell != null) {
                nurseScheduleMapper.deleteById(toCell.getId());
            }
            insertFromTemplate(hospitalId, dto.getWardId(), dto.getToNurseId(), fromDate, fromCell, opId);

            nurseScheduleMapper.update(null, new LambdaUpdateWrapper<NurseSchedule>()
                    .set(NurseSchedule::getShiftCode, afterShift)
                    .set(NurseSchedule::getDutyGroupId, null)
                    .set(NurseSchedule::getDutyGroupName, null)
                    .set(NurseSchedule::getBedRange, null)
                    .set(NurseSchedule::getIsLeader, 0)
                    .set(NurseSchedule::getIsBackup, 0)
                    .set(NurseSchedule::getRemark, "由" + toName + "顶班")
                    .set(NurseSchedule::getUpdatedBy, opId)
                    .eq(NurseSchedule::getId, fromCell.getId()));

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
        List<NurseScheduleSwapLog> rows = swapLogMapper.selectList(new LambdaQueryWrapper<NurseScheduleSwapLog>()
                .eq(NurseScheduleSwapLog::getWardId, wardId)
                .orderByDesc(NurseScheduleSwapLog::getId)
                .last("LIMIT " + lim));
        List<Map<String, Object>> list = new ArrayList<>();
        for (NurseScheduleSwapLog r : rows) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", r.getId());
            m.put("swapType", r.getSwapType());
            m.put("fromNurseName", r.getFromNurseName());
            m.put("fromDate", r.getFromDate() == null ? null : r.getFromDate().toString());
            m.put("fromShiftBefore", r.getFromShiftBefore());
            m.put("fromShiftAfter", r.getFromShiftAfter());
            m.put("toNurseName", r.getToNurseName());
            m.put("toDate", r.getToDate() == null ? null : r.getToDate().toString());
            m.put("toShiftBefore", r.getToShiftBefore());
            m.put("toShiftAfter", r.getToShiftAfter());
            m.put("reason", r.getReason());
            m.put("operatorName", r.getOperatorName());
            m.put("createTime", r.getCreateTime());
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

        List<Map<String, Object>> dutyRows = nurseScheduleMapper.selectDutyRowsForBedSync(wardId, date);

        List<Bed> beds = bedMapper.selectList(new LambdaQueryWrapper<Bed>()
                .eq(Bed::getWardId, wardId));
        Map<Integer, Long> bedNumToId = new HashMap<>();
        for (Bed b : beds) {
            Integer num = extractBedNumber(b.getBedNo());
            if (num != null) {
                bedNumToId.put(num, b.getId());
            }
        }

        List<Patient> patients = patientMapper.selectList(new LambdaQueryWrapper<Patient>()
                .eq(Patient::getWardId, wardId)
                .eq(Patient::getStatus, 1));
        Map<Long, Long> bedToPatient = new HashMap<>();
        for (Patient p : patients) {
            if (p.getBedId() != null) {
                bedToPatient.put(p.getBedId(), p.getId());
            }
        }

        boolean replaceAll = dto.getReplaceAll() == null || Boolean.TRUE.equals(dto.getReplaceAll());
        if (replaceAll) {
            relationMapper.delete(new LambdaQueryWrapper<NursePatientRelation>()
                    .eq(NursePatientRelation::getWardId, wardId));
        }

        Long assignBy = UserContext.getUserId() != null ? UserContext.getUserId() : 1L;
        String syncMode = isBlank(dto.getSyncMode()) ? "DAY" : dto.getSyncMode().trim().toUpperCase();
        int nurseCount = 0;
        int bedBoundCount = 0;
        int patientBoundCount = 0;

        // 统筹/行政/生活照护岗不参与一线包床（主班负责医嘱与统筹，护士长负责管理，护理员负责生活照护）
        Set<String> nonBedRoles = new HashSet<>(Arrays.asList("PRIMARY_DUTY", "HEAD_NURSE", "CARE_WORKER"));

        if ("EVENING".equals(syncMode) || "NIGHT".equals(syncMode)) {
            // S2: 傍晚(17:00-19:30 日七主+两头辅) / 夜间(19:30-07:30 夜班主+两头辅) 全病区接管模式
            Set<String> targetShiftCodes = "EVENING".equals(syncMode)
                    ? new HashSet<>(Arrays.asList("DAY_7", "SPLIT", "ELEVEN_7"))
                    : new HashSet<>(Arrays.asList("NIGHT", "SPLIT"));
            for (Map<String, Object> r : dutyRows) {
                if (toInt(r.get("is_work_shift")) != 1) continue;
                String role = r.get("nurse_role") != null ? String.valueOf(r.get("nurse_role")) : "";
                if (nonBedRoles.contains(role)) continue;
                String sc = r.get("shift_code") != null ? String.valueOf(r.get("shift_code")).trim().toUpperCase() : "";
                if (!targetShiftCodes.contains(sc)) continue;

                Long nurseId = toLong(r.get("nurse_id"));
                boolean any = false;
                for (Bed b : beds) {
                    Long patientId = bedToPatient.get(b.getId());
                    int rows = nurseScheduleMapper.upsertNursePatientRelation(
                            hospitalId == null ? 1L : hospitalId, nurseId, wardId, patientId, b.getId(), assignBy);
                    if (rows > 0) {
                        bedBoundCount++;
                        if (patientId != null) patientBoundCount++;
                        any = true;
                    }
                }
                if (any) nurseCount++;
            }
        } else {
            // 白班 4 组分床模式：按排班表责任组床号范围分配，排除主班/护士长/护理员
            for (Map<String, Object> r : dutyRows) {
                if (toInt(r.get("is_work_shift")) != 1) {
                    continue;
                }
                String role = r.get("nurse_role") != null ? String.valueOf(r.get("nurse_role")) : "";
                if (nonBedRoles.contains(role)) {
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
                    int rows = nurseScheduleMapper.upsertNursePatientRelation(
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
        }

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("scheduleDate", date.toString());
        res.put("syncMode", syncMode);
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

        LocalDate nextDate;
        List<String> nextShifts;
        String handoverRule;
        switch (code) {
            case "DAY_7":
                nextDate = date;
                nextShifts = Collections.singletonList("NIGHT");
                handoverRule = "19:30 全部交接给当日夜班（两头班辅助至 22:30）";
                break;
            case "NIGHT":
                nextDate = date.plusDays(1);
                nextShifts = Arrays.asList("DAY", "DAY_7", "MORNING");
                handoverRule = "次日 07:30 交接给次日白班 4 组 / 日七班 / 早班";
                break;
            case "DAY":
                nextDate = date;
                nextShifts = Arrays.asList("DAY_7", "SPLIT", "ELEVEN_7");
                handoverRule = "17:00 交接给日七班（主接管全病区）+ 两头班（辅助）";
                break;
            case "SPLIT":
                nextDate = date;
                nextShifts = Arrays.asList("NIGHT", "DAY", "DAY_7");
                handoverRule = "22:30 辅助结束交夜班；次日 07:30 交次日白班";
                break;
            case "MORNING":
                nextDate = date;
                nextShifts = Arrays.asList("DAY_7", "ELEVEN_7", "SPLIT");
                handoverRule = "15:30 交接给在岗日七 / 十一七 / 两头班";
                break;
            case "ELEVEN_7":
                nextDate = date;
                nextShifts = Collections.singletonList("NIGHT");
                handoverRule = "19:30 全部交接给当日夜班";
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

    /**
     * 小程序端：查询「我的本周排班」以及选中日期的上一班/下一班交接人
     */
    public Map<String, Object> getMyWeekSchedule(String weekStartStr, String selectedDateStr, Long wardIdOverride) {
        Nurse nurse = resolveCurrentNurse();
        Long wardId = wardIdOverride != null ? wardIdOverride : nurse.getWardId();
        LocalDate today = LocalDate.now();
        LocalDate selectedDate = isBlank(selectedDateStr) ? today : parseDate(selectedDateStr);
        LocalDate base = isBlank(weekStartStr) ? selectedDate : parseDate(weekStartStr);
        LocalDate monday = base.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
        LocalDate sunday = monday.plusDays(6);

        // 查询本周我的排班（若 selectedDate 不在本周，也顺带包含）
        LocalDate queryStart = selectedDate.isBefore(monday) ? selectedDate : monday;
        LocalDate queryEnd = selectedDate.isAfter(sunday) ? selectedDate : sunday;
        List<Map<String, Object>> myRows = nurseScheduleMapper.selectNurseSchedulesInRange(nurse.getId(), queryStart, queryEnd);
        Map<String, Map<String, Object>> myByDate = new LinkedHashMap<>();
        for (Map<String, Object> r : myRows) {
            String d = String.valueOf(r.get("schedule_date"));
            myByDate.put(d, toMyShiftCard(r));
        }

        // 若该护士排班落在其它病区，以选中日排班病区为优先
        Map<String, Object> selectedShift = myByDate.get(selectedDate.toString());
        Long effectiveWardId = wardId;
        if (selectedShift != null && selectedShift.get("wardId") != null) {
            effectiveWardId = toLong(selectedShift.get("wardId"));
        }

        List<Map<String, Object>> days = new ArrayList<>();
        String[] weekLabels = {"周一", "周二", "周三", "周四", "周五", "周六", "周日"};
        for (int i = 0; i < 7; i++) {
            LocalDate d = monday.plusDays(i);
            String ds = d.toString();
            Map<String, Object> day = new LinkedHashMap<>();
            day.put("date", ds);
            day.put("weekLabel", weekLabels[i]);
            day.put("shortDate", String.format("%02d-%02d", d.getMonthValue(), d.getDayOfMonth()));
            day.put("dayNum", d.getDayOfMonth());
            day.put("isToday", d.equals(today));
            day.put("isWeekend", i >= 5);
            day.put("myShift", myByDate.get(ds));
            days.add(day);
        }

        // 计算选中日期的上一班、下一班、同班搭档
        Map<String, Object> handover = null;
        if (selectedShift != null && Boolean.TRUE.equals(selectedShift.get("isWorkShift")) && effectiveWardId != null) {
            String shiftCode = String.valueOf(selectedShift.get("shiftCode"));
            Long myGroupId = selectedShift.get("dutyGroupId") != null ? toLong(selectedShift.get("dutyGroupId")) : null;
            handover = buildShiftNeighbors(effectiveWardId, selectedDate, shiftCode, myGroupId, nurse.getId());
        }

        // 查找从今天起未来 14 天内最近的一个工作班次（方便休息日也能看到下一次什么时候上班）
        Map<String, Object> nextWorkShift = null;
        List<Map<String, Object>> upcomingRows = nurseScheduleMapper.selectNurseSchedulesInRange(
                nurse.getId(), today, today.plusDays(14));
        LocalDateTime now = LocalDateTime.now();
        for (Map<String, Object> r : upcomingRows) {
            if (toInt(r.get("is_work_shift")) != 1) {
                continue;
            }
            LocalDate d = parseDate(String.valueOf(r.get("schedule_date")));
            String code = String.valueOf(r.get("shift_code"));
            LocalTime startTime = resolveShiftStartTime(code, r.get("segments_json") == null ? null : String.valueOf(r.get("segments_json")));
            if (startTime != null && LocalDateTime.of(d, startTime).isBefore(now)) {
                continue;
            }
            nextWorkShift = toMyShiftCard(r);
            break;
        }

        String wardName = nurse.getWardName();
        if (isBlank(wardName) && effectiveWardId != null) {
            Ward w = wardMapper.selectById(effectiveWardId);
            if (w != null) {
                wardName = w.getWardName();
            }
        }

        Map<String, Object> nurseInfo = new LinkedHashMap<>();
        nurseInfo.put("nurseId", nurse.getId());
        nurseInfo.put("realName", nurse.getRealName());
        nurseInfo.put("jobNumber", nurse.getJobNumber());
        nurseInfo.put("role", nurse.getRole());
        nurseInfo.put("wardId", effectiveWardId);
        nurseInfo.put("wardName", wardName);
        nurseInfo.put("hasWxNotice", !isBlank(nurse.getWxNoticeOpenid()));

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("nurse", nurseInfo);
        res.put("weekStart", monday.toString());
        res.put("weekEnd", sunday.toString());
        res.put("selectedDate", selectedDate.toString());
        res.put("selectedShift", selectedShift);
        res.put("handover", handover);
        res.put("nextWorkShift", nextWorkShift);
        res.put("days", days);
        res.put("remindHoursBefore", remindHoursBefore);
        res.put("earlyShiftPrevEvening", earlyShiftPrevEvening);
        return res;
    }

    /**
     * 小程序端：查询本病区整周排班矩阵（同步后台数据，附带 myNurseId 高亮本人）
     */
    public Map<String, Object> getMobileWardWeekSchedule(Long wardIdOverride, String weekStartStr) {
        Nurse nurse = resolveCurrentNurse();
        Long wardId = wardIdOverride != null ? wardIdOverride : nurse.getWardId();
        if (wardId == null) {
            throw new BusinessException("当前账号未绑定所属病区，请联系护士长配置");
        }
        Map<String, Object> matrix = getWeekSchedule(wardId, weekStartStr);
        matrix.put("myNurseId", nurse.getId());
        Ward w = wardMapper.selectById(wardId);
        matrix.put("wardName", w != null ? w.getWardName() : nurse.getWardName());
        return matrix;
    }

    /**
     * 供前端展示与定时提醒任务共用：解析某班次的上一班、下一班与同班搭档
     */
    public Map<String, Object> buildShiftNeighbors(Long wardId, LocalDate date, String shiftCode,
                                                   Long myDutyGroupId, Long myNurseId) {
        String code = isBlank(shiftCode) ? "DAY" : shiftCode.trim().toUpperCase();

        LocalDate prevDate;
        List<String> prevShifts;
        String prevRule;
        LocalDate nextDate;
        List<String> nextShifts;
        String nextRule;
        // 两头班(SPLIT)既交接给当日夜班，又在次日早交接给次日白班
        LocalDate extraNextDate = null;
        List<String> extraNextShifts = Collections.emptyList();

        switch (code) {
            case "DAY_7":
                prevDate = date.minusDays(1);
                prevShifts = Arrays.asList("NIGHT", "SPLIT");
                prevRule = "由昨日夜班 / 两头班 07:30 交接";
                nextDate = date;
                nextShifts = Arrays.asList("NIGHT", "SPLIT");
                nextRule = "19:30 交接给当日夜班";
                break;
            case "NIGHT":
                prevDate = date;
                prevShifts = Arrays.asList("DAY_7", "ELEVEN_7", "DAY", "SPLIT");
                prevRule = "由当日日七班 / 十一七 / 两头班 19:30 交接";
                nextDate = date.plusDays(1);
                nextShifts = Arrays.asList("DAY_7", "DAY", "MORNING");
                nextRule = "次日 07:30 交接给次日日七班 / 日班 / 早班";
                break;
            case "DAY":
                prevDate = date.minusDays(1);
                prevShifts = Arrays.asList("NIGHT", "SPLIT");
                prevRule = "由昨日夜班 / 两头班 07:30 交接";
                nextDate = date;
                nextShifts = Arrays.asList("ELEVEN_7", "SPLIT", "NIGHT");
                nextRule = "11:30 交接给十一七；17:00 交接给两头班 / 夜班";
                break;
            case "SPLIT":
                prevDate = date;
                prevShifts = Arrays.asList("DAY", "MORNING", "DAY_7", "ELEVEN_7");
                prevRule = "由当日白班 / 中班 17:00 交接";
                nextDate = date;
                nextShifts = Collections.singletonList("NIGHT");
                extraNextDate = date.plusDays(1);
                extraNextShifts = Arrays.asList("DAY_7", "DAY");
                nextRule = "22:30 交接给当日夜班；次日 07:30 交接给次日日七班 / 日班";
                break;
            case "MORNING":
                prevDate = date.minusDays(1);
                prevShifts = Arrays.asList("NIGHT", "SPLIT");
                prevRule = "由昨日夜班 / 两头班 07:30 交接";
                nextDate = date;
                nextShifts = Arrays.asList("ELEVEN_7", "SPLIT");
                nextRule = "15:30 交接给在岗中班 / 两头班";
                break;
            case "ELEVEN_7":
                prevDate = date;
                prevShifts = Arrays.asList("DAY", "MORNING", "DAY_7");
                prevRule = "由当日日班 / 早班 11:30 交接";
                nextDate = date;
                nextShifts = Arrays.asList("NIGHT", "SPLIT");
                nextRule = "19:30 交接给当日夜班";
                break;
            default:
                prevDate = date.minusDays(1);
                prevShifts = Collections.singletonList("NIGHT");
                prevRule = "按排班交接";
                nextDate = date;
                nextShifts = Collections.singletonList("NIGHT");
                nextRule = "按排班交接";
                break;
        }

        List<Map<String, Object>> prevNurses = enrichAndSortNeighbors(
                queryDutyNurses(wardId, prevDate, prevShifts), myDutyGroupId, myNurseId, false);

        List<Map<String, Object>> rawNext = new ArrayList<>(queryDutyNurses(wardId, nextDate, nextShifts));
        if (extraNextDate != null && !extraNextShifts.isEmpty()) {
            rawNext.addAll(queryDutyNurses(wardId, extraNextDate, extraNextShifts));
        }
        List<Map<String, Object>> nextNurses = enrichAndSortNeighbors(rawNext, myDutyGroupId, myNurseId, false);

        List<Map<String, Object>> peers = enrichAndSortNeighbors(
                queryDutyNurses(wardId, date, Collections.singletonList(code)), myDutyGroupId, myNurseId, true);

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("prevDate", prevDate.toString());
        res.put("prevRule", prevRule);
        res.put("prevNurses", prevNurses);
        res.put("nextDate", nextDate.toString());
        res.put("nextRule", nextRule);
        res.put("nextNurses", nextNurses);
        res.put("peers", peers);
        return res;
    }

    /**
     * 解析工作班次首段上班时间（如 07:30 / 11:30 / 17:00 / 19:30）
     */
    public LocalTime resolveShiftStartTime(String shiftCode, String segmentsJson) {
        List<Object> segs = parseJsonList(segmentsJson);
        if (!segs.isEmpty() && segs.get(0) instanceof Map) {
            Object start = ((Map<?, ?>) segs.get(0)).get("start");
            if (start != null && !String.valueOf(start).trim().isEmpty()) {
                try {
                    return LocalTime.parse(String.valueOf(start).trim());
                } catch (Exception ignored) {
                }
            }
        }
        if (shiftCode == null) {
            return null;
        }
        switch (shiftCode.trim().toUpperCase()) {
            case "DAY_7":
            case "DAY":
            case "MORNING":
                return LocalTime.of(7, 30);
            case "ELEVEN_7":
                return LocalTime.of(11, 30);
            case "SPLIT":
                return LocalTime.of(17, 0);
            case "NIGHT":
                return LocalTime.of(19, 30);
            default:
                return null;
        }
    }

    /**
     * 计算微信提醒时间：
     *  - 常规班次：上班前 remindHoursBefore 小时（默认 3 小时）
     *  - 早班特殊处理：若提前后落在凌晨 00:00 ~ 05:59（如 07:30 上班减 3h 为 04:30），改为前一天晚上 21:00 提醒
     */
    public RemindSchedule computeRemindSchedule(LocalDate scheduleDate, LocalTime shiftStartTime) {
        if (scheduleDate == null || shiftStartTime == null) {
            return null;
        }
        LocalDateTime shiftStart = LocalDateTime.of(scheduleDate, shiftStartTime);
        int hours = remindHoursBefore > 0 ? remindHoursBefore : 3;
        LocalDateTime rawRemind = shiftStart.minusHours(hours);
        if (rawRemind.toLocalTime().isBefore(LocalTime.of(6, 0))) {
            LocalTime evening = parseEveningTime(earlyShiftPrevEvening);
            LocalDateTime prevEvening = LocalDateTime.of(scheduleDate.minusDays(1), evening);
            return new RemindSchedule(shiftStart, prevEvening, true);
        }
        return new RemindSchedule(shiftStart, rawRemind, false);
    }

    public static class RemindSchedule {
        private final LocalDateTime shiftStart;
        private final LocalDateTime remindAt;
        private final boolean earlyShiftAdjusted;

        public RemindSchedule(LocalDateTime shiftStart, LocalDateTime remindAt, boolean earlyShiftAdjusted) {
            this.shiftStart = shiftStart;
            this.remindAt = remindAt;
            this.earlyShiftAdjusted = earlyShiftAdjusted;
        }

        public LocalDateTime getShiftStart() { return shiftStart; }
        public LocalDateTime getRemindAt() { return remindAt; }
        public boolean isEarlyShiftAdjusted() { return earlyShiftAdjusted; }
    }

    private LocalTime parseEveningTime(String str) {
        try {
            if (!isBlank(str)) {
                return LocalTime.parse(str.trim());
            }
        } catch (Exception ignored) {
        }
        return LocalTime.of(21, 0);
    }

    private Map<String, Object> toMyShiftCard(Map<String, Object> r) {
        Map<String, Object> m = new LinkedHashMap<>();
        String dateStr = String.valueOf(r.get("schedule_date"));
        String code = String.valueOf(r.get("shift_code"));
        boolean isWork = toInt(r.get("is_work_shift")) == 1;
        m.put("id", r.get("id"));
        m.put("wardId", r.get("ward_id"));
        m.put("wardName", r.get("ward_name"));
        m.put("scheduleDate", dateStr);
        m.put("shiftCode", code);
        m.put("shiftName", r.get("shift_name"));
        m.put("shortName", r.get("short_name"));
        m.put("color", r.get("color"));
        m.put("isWorkShift", isWork);
        m.put("crossDay", toInt(r.get("cross_day")) == 1);
        m.put("timeDesc", r.get("time_desc"));
        m.put("dutyGroupId", r.get("duty_group_id"));
        m.put("dutyGroupName", r.get("duty_group_name"));
        m.put("bedRange", r.get("bed_range"));
        m.put("isLeader", toInt(r.get("is_leader")) == 1);
        m.put("isBackup", toInt(r.get("is_backup")) == 1);
        m.put("remark", r.get("remark"));
        if (isWork) {
            LocalTime startTime = resolveShiftStartTime(code, r.get("segments_json") == null ? null : String.valueOf(r.get("segments_json")));
            if (startTime != null) {
                RemindSchedule rs = computeRemindSchedule(parseDate(dateStr), startTime);
                if (rs != null) {
                    m.put("shiftStartTime", startTime.format(DateTimeFormatter.ofPattern("HH:mm")));
                    m.put("remindAt", rs.getRemindAt().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")));
                    m.put("earlyShiftAdjusted", rs.isEarlyShiftAdjusted());
                }
            }
        }
        return m;
    }

    private List<Map<String, Object>> enrichAndSortNeighbors(List<Map<String, Object>> list,
                                                             Long myDutyGroupId, Long myNurseId,
                                                             boolean excludeSelf) {
        if (list == null || list.isEmpty()) {
            return Collections.emptyList();
        }
        List<Map<String, Object>> res = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Map<String, Object> item : list) {
            Long nid = item.get("nurseId") != null ? toLong(item.get("nurseId")) : null;
            if (excludeSelf && nid != null && nid.equals(myNurseId)) {
                continue;
            }
            String dedupKey = nid + "_" + item.get("shiftCode");
            if (!seen.add(dedupKey)) {
                continue;
            }
            Map<String, Object> copy = new LinkedHashMap<>(item);
            Long gid = item.get("dutyGroupId") != null ? toLong(item.get("dutyGroupId")) : null;
            boolean sameGroup = myDutyGroupId != null && gid != null && myDutyGroupId.equals(gid);
            copy.put("sameGroup", sameGroup);
            res.add(copy);
        }
        res.sort((a, b) -> {
            boolean sa = Boolean.TRUE.equals(a.get("sameGroup"));
            boolean sb = Boolean.TRUE.equals(b.get("sameGroup"));
            if (sa != sb) return sa ? -1 : 1;
            boolean la = Boolean.TRUE.equals(a.get("isLeader"));
            boolean lb = Boolean.TRUE.equals(b.get("isLeader"));
            if (la != lb) return la ? -1 : 1;
            return Long.compare(toLong(a.get("nurseId")), toLong(b.get("nurseId")));
        });
        return res;
    }

    private Nurse resolveCurrentNurse() {
        Long uid = UserContext.getUserId();
        if (uid == null) {
            throw new BusinessException(401, "未登录或登录已失效");
        }
        Nurse nurse = null;
        if (UserContext.isMiniapp()) {
            if (sysUserMapper != null) {
                SysUser su = sysUserMapper.selectById(uid);
                if (su != null && su.getBindStatus() != null && su.getBindStatus() == 1 && su.getBindRefId() != null) {
                    if ("PATIENT".equals(su.getRole())) {
                        throw new BusinessException(403, "排班信息仅对医护人员开放");
                    }
                    nurse = nurseMapper.selectById(su.getBindRefId());
                }
            }
        } else {
            nurse = nurseMapper.selectById(uid);
        }
        if (nurse == null) {
            throw new BusinessException("当前账号未绑定医护档案，请先绑定工号");
        }
        return nurse;
    }

    private List<Map<String, Object>> queryDutyNurses(Long wardId, LocalDate date, List<String> shiftCodes) {
        if (wardId == null || shiftCodes.isEmpty()) {
            return Collections.emptyList();
        }
        List<Map<String, Object>> rows = nurseScheduleMapper.selectDutyNurses(wardId, date, shiftCodes);
        List<Map<String, Object>> res = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("nurseId", r.get("nurse_id"));
            m.put("realName", r.get("real_name"));
            m.put("jobNumber", r.get("job_number"));
            m.put("phone", r.get("phone"));
            m.put("role", r.get("role"));
            m.put("shiftCode", r.get("shift_code"));
            m.put("shiftName", r.get("shift_name"));
            m.put("shortName", r.get("short_name"));
            m.put("timeDesc", r.get("time_desc"));
            m.put("color", r.get("color"));
            m.put("dutyGroupId", r.get("duty_group_id"));
            m.put("dutyGroupName", r.get("duty_group_name"));
            m.put("bedRange", r.get("bed_range"));
            m.put("isLeader", toInt(r.get("is_leader")) == 1);
            m.put("isBackup", toInt(r.get("is_backup")) == 1);
            m.put("remark", r.get("remark"));
            res.add(m);
        }
        return res;
    }

    private void insertFromTemplate(Long hospitalId, Long wardId, Long nurseId, LocalDate date,
                                    NurseSchedule tpl, Long opId) {
        NurseSchedule entity = new NurseSchedule();
        entity.setHospitalId(hospitalId == null ? 1L : hospitalId);
        entity.setWardId(wardId);
        entity.setNurseId(nurseId);
        entity.setScheduleDate(date);
        entity.setShiftCode(tpl.getShiftCode());
        entity.setDutyGroupId(tpl.getDutyGroupId());
        entity.setDutyGroupName(tpl.getDutyGroupName());
        entity.setBedRange(tpl.getBedRange());
        entity.setIsLeader(tpl.getIsLeader());
        entity.setIsBackup(tpl.getIsBackup());
        entity.setRemark(tpl.getRemark());
        entity.setCreatedBy(opId);
        entity.setUpdatedBy(opId);
        nurseScheduleMapper.insert(entity);
    }

    private NurseSchedule findCell(Long wardId, Long nurseId, LocalDate date) {
        return nurseScheduleMapper.selectOne(new LambdaQueryWrapper<NurseSchedule>()
                .eq(NurseSchedule::getWardId, wardId)
                .eq(NurseSchedule::getNurseId, nurseId)
                .eq(NurseSchedule::getScheduleDate, date)
                .last("LIMIT 1"));
    }

    private void writeSwapLog(Long hospitalId, Long wardId, String swapType,
                              Long fromNurseId, String fromNurseName, LocalDate fromDate,
                              String fromBefore, String fromAfter,
                              Long toNurseId, String toNurseName, LocalDate toDate,
                              String toBefore, String toAfter, String reason) {
        NurseScheduleSwapLog logEntity = new NurseScheduleSwapLog();
        logEntity.setHospitalId(hospitalId == null ? 1L : hospitalId);
        logEntity.setWardId(wardId);
        logEntity.setSwapType(swapType);
        logEntity.setFromNurseId(fromNurseId);
        logEntity.setFromNurseName(fromNurseName);
        logEntity.setFromDate(fromDate);
        logEntity.setFromShiftBefore(fromBefore);
        logEntity.setFromShiftAfter(fromAfter);
        logEntity.setToNurseId(toNurseId);
        logEntity.setToNurseName(toNurseName);
        logEntity.setToDate(toDate);
        logEntity.setToShiftBefore(toBefore);
        logEntity.setToShiftAfter(toAfter);
        logEntity.setReason(reason);
        logEntity.setOperatorId(UserContext.getUserId());
        logEntity.setOperatorName(currentOperatorName());
        swapLogMapper.insert(logEntity);
    }

    private String queryNurseName(Long nurseId) {
        Nurse nurse = nurseMapper.selectById(nurseId);
        return nurse == null || nurse.getRealName() == null ? ("医护#" + nurseId) : nurse.getRealName();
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

    private Long resolveHospitalId(Long wardId) {
        Long hid = TenantContext.getHospitalId();
        if (hid != null) return hid;
        try {
            Ward ward = wardMapper.selectById(wardId);
            return ward == null || ward.getHospitalId() == null ? 1L : ward.getHospitalId();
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
