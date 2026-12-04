package com.patient.io.service;

import com.alibaba.fastjson2.JSON;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.patient.io.common.BusinessException;
import com.patient.io.common.TenantContext;
import com.patient.io.common.UserContext;
import com.patient.io.dto.BedHandoverDtos;
import com.patient.io.dto.HandoverSaveDTO;
import com.patient.io.dto.NurseHandoverSubmitDTO;
import com.patient.io.dto.ScheduleDtos;
import com.patient.io.entity.Bed;
import com.patient.io.entity.DailySummary;
import com.patient.io.entity.InfusionRecord;
import com.patient.io.entity.Nurse;
import com.patient.io.entity.NursePatientRelation;
import com.patient.io.entity.Patient;
import com.patient.io.entity.RecordCorrectionRequest;
import com.patient.io.entity.ShiftHandover;
import com.patient.io.entity.ShiftHandoverSpecial;
import com.patient.io.entity.SysAdminUser;
import com.patient.io.entity.SysUser;
import com.patient.io.entity.Ward;
import com.patient.io.mapper.BedMapper;
import com.patient.io.mapper.DailySummaryMapper;
import com.patient.io.mapper.InfusionRecordMapper;
import com.patient.io.mapper.NurseMapper;
import com.patient.io.mapper.NursePatientRelationMapper;
import com.patient.io.mapper.NurseScheduleMapper;
import com.patient.io.mapper.PatientMapper;
import com.patient.io.mapper.RecordCorrectionRequestMapper;
import com.patient.io.mapper.ShiftHandoverMapper;
import com.patient.io.mapper.ShiftHandoverSpecialMapper;
import com.patient.io.mapper.SysAdminUserMapper;
import com.patient.io.mapper.SysUserMapper;
import com.patient.io.mapper.WardMapper;
import com.patient.io.vo.ShiftHandoverVO;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 交班工作台。
 *
 * 过去夜查房页的「护士长叮嘱」只是一个 ref，刷新即丢，交班也没有任何状态，
 * 出了问题无从追溯。这里把交班当成一张有状态的单据：
 *   DRAFT（可编辑）→ SUBMITTED（已提交，锁定）→ CONFIRMED（接班护士在小程序端签名确认）
 * PC 端只记录「谁、什么时候、哪个班次」提交；电子签名与接班确认在小程序端完成。
 */
@Slf4j
@Service
public class ShiftHandoverService {

    @Autowired
    private ShiftHandoverMapper shiftHandoverMapper;

    @Autowired
    private ShiftHandoverSpecialMapper handoverSpecialMapper;

    @Autowired
    private PatientMapper patientMapper;

    @Autowired
    private RecordCorrectionRequestMapper correctionRequestMapper;

    @Autowired
    private DailySummaryMapper dailySummaryMapper;

    @Autowired
    private InfusionRecordMapper infusionRecordMapper;

    @Autowired
    private WardMapper wardMapper;

    @Autowired
    private NurseMapper nurseMapper;

    @Autowired
    private SysAdminUserMapper adminUserMapper;

    @Autowired
    private SysUserMapper sysUserMapper;

    @Autowired
    private BedMapper bedMapper;

    @Autowired
    private NursePatientRelationMapper relationMapper;

    @Autowired
    private NurseScheduleMapper nurseScheduleMapper;

    @Lazy
    @Autowired
    private BedHandoverService bedHandoverService;

    @Lazy
    @Autowired
    private ScheduleService scheduleService;

    public ShiftHandoverVO getCurrent(Long wardId, String shiftDate, String shiftType) {
        LocalDate date = parseDate(shiftDate);
        String type = normalizeShiftType(shiftType);
        ShiftHandoverVO vo = shiftHandoverMapper.selectCurrent(wardId, date, type);
        return vo == null ? null : enrichVO(vo);
    }

    /**
     * 保存草稿。已提交/已确认的单据不允许再改内容，要改必须先撤销提交。
     */
    @Transactional(rollbackFor = Exception.class)
    public ShiftHandoverVO save(HandoverSaveDTO dto) {
        LocalDate date = parseDate(dto.getShiftDate());
        String type = normalizeShiftType(dto.getShiftType());
        ShiftHandoverVO current = getCurrent(dto.getWardId(), date.toString(), type);

        if (current == null) {
            Long hospitalId = resolveHospitalId(dto.getWardId());
            LocalDateTime now = LocalDateTime.now();
            ShiftHandover entity = new ShiftHandover();
            entity.setHospitalId(hospitalId == null ? 1L : hospitalId);
            entity.setWardId(dto.getWardId());
            entity.setShiftDate(date);
            entity.setShiftType(type);
            entity.setStatus("DRAFT");
            entity.setMemo(nullToEmpty(dto.getMemo()));
            entity.setReportText(nullToEmpty(dto.getReportText()));
            entity.setCreateTime(now);
            entity.setUpdateTime(now);
            shiftHandoverMapper.insert(entity);
        } else {
            if (!"DRAFT".equals(current.getStatus())) {
                throw new BusinessException("该班次交班已提交，如需修改请先撤销提交");
            }
            shiftHandoverMapper.update(null, new LambdaUpdateWrapper<ShiftHandover>()
                    .set(ShiftHandover::getMemo, nullToEmpty(dto.getMemo()))
                    .set(ShiftHandover::getReportText, nullToEmpty(dto.getReportText()))
                    .set(ShiftHandover::getUpdateTime, LocalDateTime.now())
                    .eq(ShiftHandover::getId, current.getId()));
        }
        return getCurrent(dto.getWardId(), date.toString(), type);
    }

    /**
     * 提交交班：记录提交人、时间、班次，并把当时的病区统计快照存下来。
     * 之后即便患者数据变化，也能还原「交班那一刻」的情况。
     */
    @Transactional(rollbackFor = Exception.class)
    public ShiftHandoverVO submit(Long id) {
        ShiftHandoverVO vo = requireById(id);
        if (!"DRAFT".equals(vo.getStatus())) {
            throw new BusinessException("该交班已提交，无需重复提交");
        }
        if (isBlank(vo.getMemo()) && isBlank(vo.getReportText())) {
            throw new BusinessException("交班内容为空，请先填写叮嘱或交班报告");
        }

        int patientCount = safeInt(patientMapper.selectCount(new LambdaQueryWrapper<Patient>()
                .eq(Patient::getWardId, vo.getWardId())
                .eq(Patient::getStatus, 1)));
        int pendingFeedback = safeInt(correctionRequestMapper.selectCount(new LambdaQueryWrapper<RecordCorrectionRequest>()
                .eq(RecordCorrectionRequest::getWardId, vo.getWardId())
                .eq(RecordCorrectionRequest::getStatus, "PENDING")));
        int abnormal = safeInt(dailySummaryMapper.selectCount(new LambdaQueryWrapper<DailySummary>()
                .eq(DailySummary::getWardId, vo.getWardId())
                .eq(DailySummary::getRecordDate, LocalDate.now())
                .eq(DailySummary::getIsAbnormal, 1)));
        int infusing = safeInt(infusionRecordMapper.selectCount(new LambdaQueryWrapper<InfusionRecord>()
                .eq(InfusionRecord::getWardId, vo.getWardId())
                .eq(InfusionRecord::getStatus, "INFUSING")));

        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("patientCount", patientCount);
        stats.put("pendingFeedback", pendingFeedback);
        stats.put("abnormalBalance", abnormal);
        stats.put("infusing", infusing);

        LocalDateTime now = LocalDateTime.now();
        String submitter = currentUserName();
        shiftHandoverMapper.update(null, new LambdaUpdateWrapper<ShiftHandover>()
                .set(ShiftHandover::getStatus, "SUBMITTED")
                .set(ShiftHandover::getSubmitBy, UserContext.getUserId())
                .set(ShiftHandover::getSubmitByName, submitter)
                .set(ShiftHandover::getSubmitTime, now)
                .set(ShiftHandover::getPatientCount, patientCount)
                .set(ShiftHandover::getStatsJson, JSON.toJSONString(stats))
                .set(ShiftHandover::getUpdateTime, now)
                .eq(ShiftHandover::getId, id)
                .eq(ShiftHandover::getStatus, "DRAFT"));

        log.info("交班已提交: id={}, wardId={}, by={}", id, vo.getWardId(), submitter);
        return requireById(id);
    }

    /** 撤销提交：接班人还没确认时，护士长可以撤回继续修改 */
    @Transactional(rollbackFor = Exception.class)
    public ShiftHandoverVO reopen(Long id) {
        ShiftHandoverVO vo = requireById(id);
        if ("CONFIRMED".equals(vo.getStatus())) {
            throw new BusinessException("接班人已确认，不能再撤销");
        }
        if (!"SUBMITTED".equals(vo.getStatus()) && !"LOCKED".equals(vo.getStatus())) {
            throw new BusinessException("当前状态无需撤销");
        }
        shiftHandoverMapper.update(null, new LambdaUpdateWrapper<ShiftHandover>()
                .set(ShiftHandover::getStatus, "DRAFT")
                .set(ShiftHandover::getUpdateTime, LocalDateTime.now())
                .eq(ShiftHandover::getId, id));
        return requireById(id);
    }

    /**
     * 接班护士在小程序端确认接班（记录签名）。
     */
    @Transactional(rollbackFor = Exception.class)
    public ShiftHandoverVO receive(Long id, String receiverName, String signatureUrl) {
        ShiftHandoverVO vo = requireById(id);
        if (!"SUBMITTED".equals(vo.getStatus())) {
            throw new BusinessException("当前交班不是「已提交」状态，无法确认接班");
        }
        LocalDateTime now = LocalDateTime.now();
        shiftHandoverMapper.update(null, new LambdaUpdateWrapper<ShiftHandover>()
                .set(ShiftHandover::getStatus, "CONFIRMED")
                .set(ShiftHandover::getReceiverId, UserContext.getUserId())
                .set(ShiftHandover::getReceiverName, isBlank(receiverName) ? "接班护士" : receiverName)
                .set(ShiftHandover::getReceiveTime, now)
                .set(ShiftHandover::getSignatureUrl, signatureUrl)
                .set(ShiftHandover::getUpdateTime, now)
                .eq(ShiftHandover::getId, id));
        return requireById(id);
    }

    /**
     * 责任护士直接在小程序端提交本班交班：
     * 1) 自动汇总当前班次的电子活页交班本为交班报告；
     * 2) 记录交班护士指定的下一班接班护士（支持单选/多选；未传时自动按排班表下一班填充）；
     * 3) 自动锁定为 SUBMITTED，等待目标接班护士手写签名并自动移交床位管辖权。
     */
    @Transactional(rollbackFor = Exception.class)
    public ShiftHandoverVO nurseSubmit(NurseHandoverSubmitDTO dto) {
        if (dto == null || dto.getWardId() == null) {
            throw new BusinessException("请先选择所属病区");
        }
        LocalDate date = parseDate(dto.getShiftDate());
        String type = normalizeShiftType(dto.getShiftType());

        // 1. 生成或沿用报告正文（只汇总文本，不覆盖同班次其他护士的交班单）
        String reportText = dto.getReportText();
        boolean useBedSheet = dto.getUseBedSheet() == null || Boolean.TRUE.equals(dto.getUseBedSheet());
        if (isBlank(reportText) && useBedSheet) {
            Map<String, Object> built = bedHandoverService.buildReportSummary(dto.getWardId(), date.toString(), type);
            Object txt = built.get("reportText");
            reportText = txt == null ? "" : String.valueOf(txt);
        }

        // 2. 解析目标接班护士（未传时自动关联排班表下一班）
        List<Long> receiverIds = new ArrayList<>();
        if (dto.getTargetReceiverIds() != null) {
            for (Long rid : dto.getTargetReceiverIds()) {
                if (rid != null && rid > 0 && !receiverIds.contains(rid)) {
                    receiverIds.add(rid);
                }
            }
        }
        if (receiverIds.isEmpty()) {
            try {
                Map<String, Object> roster = scheduleService.getHandoverRoster(dto.getWardId(), date.toString(), type);
                @SuppressWarnings("unchecked")
                List<Map<String, Object>> nextDuty = (List<Map<String, Object>>) roster.get("nextDuty");
                if (nextDuty != null) {
                    for (Map<String, Object> n : nextDuty) {
                        Object nid = n.get("nurseId");
                        if (nid instanceof Number) {
                            long val = ((Number) nid).longValue();
                            if (val > 0 && !receiverIds.contains(val)) {
                                receiverIds.add(val);
                            }
                        }
                    }
                }
            } catch (Exception e) {
                log.debug("自动读取下一班排班失败: {}", e.getMessage());
            }
        }
        if (receiverIds.isEmpty()) {
            throw new BusinessException("请至少选择一位下一班接班护士");
        }

        List<Nurse> targetNurses = nurseMapper.selectBatchIds(receiverIds);
        Map<Long, String> idToName = new HashMap<>();
        if (targetNurses != null) {
            for (Nurse n : targetNurses) {
                idToName.put(n.getId(), n.getRealName());
            }
        }
        String idsStr = receiverIds.stream().map(String::valueOf).collect(Collectors.joining(","));
        String namesStr = receiverIds.stream()
                .map(rid -> idToName.getOrDefault(rid, "护士#" + rid))
                .collect(Collectors.joining("、"));

        // 3. 每次护士提交交班直接新建一条独立交班单（支持同病区同班次多位护士/多轮交接互不冲突）
        Long hospitalId = resolveHospitalId(dto.getWardId());
        Long submitNurseId = resolveCurrentNurseId();
        LocalDateTime now = LocalDateTime.now();

        ShiftHandover entity = new ShiftHandover();
        entity.setHospitalId(hospitalId == null ? 1L : hospitalId);
        entity.setWardId(dto.getWardId());
        entity.setShiftDate(date);
        entity.setShiftType(type);
        entity.setStatus("DRAFT");
        entity.setMemo(nullToEmpty(dto.getMemo()));
        entity.setReportText(nullToEmpty(reportText));
        entity.setTargetReceiverIds(idsStr);
        entity.setTargetReceiverNames(namesStr);
        entity.setCreateTime(now);
        entity.setUpdateTime(now);
        shiftHandoverMapper.insert(entity);

        ShiftHandoverVO submitted = submit(entity.getId());
        if (submitNurseId != null && !submitNurseId.equals(submitted.getSubmitBy())) {
            shiftHandoverMapper.update(null, new LambdaUpdateWrapper<ShiftHandover>()
                    .set(ShiftHandover::getSubmitBy, submitNurseId)
                    .eq(ShiftHandover::getId, submitted.getId()));
            submitted = requireById(submitted.getId());
        }
        return submitted;
    }

    /**
     * 小程序端接班确认：电子签名必填，签完名后自动将床位管辖权移交给接班护士（全程无需手动勾选病人）。
     */
    @Transactional(rollbackFor = Exception.class)
    public ShiftHandoverVO receiveWithSignature(Long id, String receiverName, String signatureUrl) {
        if (isBlank(signatureUrl)) {
            throw new BusinessException("请先手写签名，再确认接班");
        }
        ShiftHandoverVO vo = requireById(id);
        assertWardVisible(vo);

        Long currentNurseId = resolveCurrentNurseId();
        boolean isSubmitter = currentNurseId != null && currentNurseId.equals(vo.getSubmitBy());
        Set<Long> allowed = parseIdSet(vo.getTargetReceiverIds());
        if (!allowed.isEmpty()) {
            // 指定了接班护士时，必须由指定接班人本人签名（交班人本人或他人不可代签）
            if (currentNurseId == null || !allowed.contains(currentNurseId)) {
                throw new BusinessException(403, "该交班已指定由「" + vo.getTargetReceiverNames() + "」接班，请由指定接班人本人签名确认");
            }
        } else if (isSubmitter) {
            // 未指定接班人时，交班人本人也不能自己给自己签名接班
            throw new BusinessException(403, "您是本班交班人，请由下一班接班护士签名确认");
        }

        // 1. 落库接班签名与状态
        receive(id, receiverName, signatureUrl);

        // 2. 自动移交床位管辖权（零手动勾选病人）
        int transferredCount = 0;
        String transferredBedNos = "";
        if (currentNurseId != null && vo.getWardId() != null) {
            Map<String, Object> transferRes = autoTransferBedsOnReceive(vo, currentNurseId);
            transferredCount = ((Number) transferRes.getOrDefault("count", 0)).intValue();
            transferredBedNos = String.valueOf(transferRes.getOrDefault("bedNos", ""));
        }

        shiftHandoverMapper.update(null, new LambdaUpdateWrapper<ShiftHandover>()
                .set(ShiftHandover::getHandoverBedCount, transferredCount)
                .set(ShiftHandover::getHandoverBedNos, transferredBedNos)
                .set(ShiftHandover::getReceiverId, currentNurseId != null ? currentNurseId : UserContext.getUserId())
                .eq(ShiftHandover::getId, id));

        // 3. 联动确认同病区当日处于「待接班确认」状态的特殊交接班表，避免护士重复手写签名确认
        autoConfirmSpecialHandoverOnReceive(vo, currentNurseId, receiverName, signatureUrl);

        return requireById(id);
    }

    /**
     * 活页交班手写签名接班完成后，自动同步确认同病区当日及之前所有待接班确认的特殊交接班记录
     * （含跨天夜班/历史遗留未确认单据），复用本次采集的电子签名，消除两套交班单重复确认的冗余操作。
     */
    private void autoConfirmSpecialHandoverOnReceive(ShiftHandoverVO vo,
                                                     Long currentNurseId,
                                                     String receiverName,
                                                     String signatureUrl) {
        if (vo == null || vo.getWardId() == null) {
            return;
        }
        try {
            LambdaQueryWrapper<ShiftHandoverSpecial> wrapper = new LambdaQueryWrapper<ShiftHandoverSpecial>()
                    .eq(ShiftHandoverSpecial::getWardId, vo.getWardId())
                    .eq(ShiftHandoverSpecial::getStatus, "SUBMITTED")
                    .isNull(ShiftHandoverSpecial::getSuccessorConfirmTime);
            if (vo.getShiftDate() != null) {
                wrapper.le(ShiftHandoverSpecial::getHandoverDate, vo.getShiftDate());
            }
            List<ShiftHandoverSpecial> pendingSpecials = handoverSpecialMapper.selectList(wrapper);
            if (pendingSpecials == null || pendingSpecials.isEmpty()) {
                return;
            }
            LocalDateTime now = LocalDateTime.now();
            String finalReceiverName = !isBlank(receiverName) ? receiverName.trim() : currentUserName();
            for (ShiftHandoverSpecial sp : pendingSpecials) {
                // 若指定了其他接班护士，非本人且非管理者不代签
                if (sp.getSuccessorNurseId() != null && currentNurseId != null
                        && !sp.getSuccessorNurseId().equals(currentNurseId)) {
                    String role = UserContext.getRole();
                    boolean isMgr = "HEAD_NURSE".equals(role) || "SUPER_ADMIN".equals(role) || "HOSPITAL_ADMIN".equals(role);
                    if (!isMgr) {
                        continue;
                    }
                }
                if (sp.getSuccessorNurseId() == null && currentNurseId != null) {
                    sp.setSuccessorNurseId(currentNurseId);
                }
                if (!isBlank(finalReceiverName)) {
                    sp.setSuccessorNurseName(finalReceiverName);
                }
                sp.setSuccessorSignatureUrl(signatureUrl);
                sp.setSuccessorConfirmTime(now);
                handoverSpecialMapper.updateById(sp);
                log.info("活页交班签名已自动联动确认特殊交接班表: specialId={}, wardId={}, date={}",
                        sp.getId(), vo.getWardId(), sp.getHandoverDate());
            }
        } catch (Exception e) {
            log.warn("联动确认特殊交接班表失败（不影响主交班）: {}", e.getMessage());
        }
    }

    /**
     * 接班签名后自动移交床位管辖权：
     * 优先将交班人名下在本病区管辖的床位直接移交给接班护士（并解除交班人旧绑定）；
     * 若交班人名下暂无绑定床位，则自动按排班表同步当日床位。
     */
    private Map<String, Object> autoTransferBedsOnReceive(ShiftHandoverVO vo, Long receiverNurseId) {
        Map<String, Object> result = new HashMap<>();
        Long wardId = vo.getWardId();
        Long hospitalId = resolveHospitalId(wardId);
        Long submitNurseId = vo.getSubmitBy();
        Long assignBy = receiverNurseId;

        List<NursePatientRelation> fromRels = Collections.emptyList();
        if (submitNurseId != null && !submitNurseId.equals(receiverNurseId)) {
            fromRels = relationMapper.selectList(new LambdaQueryWrapper<NursePatientRelation>()
                    .eq(NursePatientRelation::getWardId, wardId)
                    .eq(NursePatientRelation::getNurseId, submitNurseId));
        }

        List<String> bedNoList = new ArrayList<>();
        if (!fromRels.isEmpty()) {
            Set<Long> bedIds = fromRels.stream()
                    .map(NursePatientRelation::getBedId)
                    .filter(b -> b != null && b > 0)
                    .collect(Collectors.toCollection(LinkedHashSet::new));
            Map<Long, String> bedNoMap = new HashMap<>();
            if (!bedIds.isEmpty()) {
                List<Bed> beds = bedMapper.selectBatchIds(bedIds);
                if (beds != null) {
                    for (Bed b : beds) {
                        bedNoMap.put(b.getId(), b.getBedNo());
                    }
                }
            }
            for (NursePatientRelation rel : fromRels) {
                if (rel.getBedId() == null) continue;
                nurseScheduleMapper.upsertNursePatientRelation(
                        hospitalId == null ? 1L : hospitalId,
                        receiverNurseId,
                        wardId,
                        rel.getPatientId(),
                        rel.getBedId(),
                        assignBy
                );
                String bNo = bedNoMap.get(rel.getBedId());
                if (bNo != null && !bedNoList.contains(bNo)) {
                    bedNoList.add(bNo);
                }
            }
            // 移除交班人的旧床位绑定，完成管辖权正式移交
            relationMapper.delete(new LambdaQueryWrapper<NursePatientRelation>()
                    .eq(NursePatientRelation::getWardId, wardId)
                    .eq(NursePatientRelation::getNurseId, submitNurseId));

            result.put("count", bedIds.size());
            result.put("bedNos", String.join("、", bedNoList));
            log.info("交班自动移交床位完成: handoverId={}, fromNurse={}, toNurse={}, beds={}",
                    vo.getId(), submitNurseId, receiverNurseId, bedNoList);
            return result;
        }

        // 兜底：若交班人名下无显式床位，尝试按排班表自动同步今日排班床位
        try {
            ScheduleDtos.SyncBedsRequest syncReq = new ScheduleDtos.SyncBedsRequest();
            syncReq.setWardId(wardId);
            syncReq.setScheduleDate(LocalDate.now().toString());
            syncReq.setReplaceAll(false);
            Map<String, Object> syncRes = scheduleService.syncScheduleToBeds(syncReq);
            int bound = ((Number) syncRes.getOrDefault("bedBoundCount", 0)).intValue();
            result.put("count", bound);
            result.put("bedNos", bound > 0 ? "已按排班自动同步 " + bound + " 张床位" : "");
        } catch (Exception e) {
            log.debug("排班兜底同步床位跳过: {}", e.getMessage());
            result.put("count", 0);
            result.put("bedNos", "");
        }
        return result;
    }

    private Long resolveCurrentNurseId() {
        UserContext.CurrentUserInfo info = UserContext.get();
        if (info == null || info.getUserId() == null) return null;
        Long uid = info.getUserId();
        // 1. 小程序微信登录必带 openid，此时 uid 一定是 sys_user.id，必须通过 sys_user.bind_ref_id 还原真实 nurse.id
        if (!isBlank(info.getOpenid())) {
            try {
                SysUser su = sysUserMapper.selectById(uid);
                if (su != null && su.getBindRefId() != null) {
                    return su.getBindRefId();
                }
            } catch (Exception ignored) {
            }
            return null;
        }
        // 2. PC 后台管理员登录（utype="ADMIN"），非护士实体
        if ("ADMIN".equalsIgnoreCase(info.getUserType())) {
            return null;
        }
        // 3. PC 后台护士工号登录（无 openid，utype="NURSE"），uid 直接就是 nurse.id
        return uid;
    }

    private static Set<Long> parseIdSet(String csv) {
        Set<Long> set = new LinkedHashSet<>();
        if (isBlank(csv)) return set;
        for (String part : csv.split(",")) {
            try {
                if (!part.trim().isEmpty()) {
                    set.add(Long.parseLong(part.trim()));
                }
            } catch (NumberFormatException ignored) {
            }
        }
        return set;
    }

    /** 护士只能看/签本人所属病区的交班；护士长与管理员不受限 */
    private void assertWardVisible(ShiftHandoverVO vo) {
        String role = UserContext.getRole();
        if ("HEAD_NURSE".equals(role) || "SUPER_ADMIN".equals(role) || "HOSPITAL_ADMIN".equals(role)) {
            return;
        }
        Long nurseId = resolveCurrentNurseId();
        if (nurseId == null || vo.getWardId() == null) {
            return;
        }
        try {
            Nurse nurse = nurseMapper.selectById(nurseId);
            Long wardId = nurse == null ? null : nurse.getWardId();
            if (wardId != null && !wardId.equals(vo.getWardId())) {
                throw new BusinessException(403, "该交班不属于您所在病区，无法确认");
            }
        } catch (BusinessException e) {
            throw e;
        } catch (Exception ignored) {
            // 查询失败不阻断，交给后续业务校验
        }
    }

    public ShiftHandoverVO detail(Long id) {
        ShiftHandoverVO vo = requireById(id);
        assertWardVisible(vo);
        fillSignPermission(vo, resolveCurrentNurseId());
        return vo;
    }

    /**
     * 统一计算当前登录护士对某张交班单的接班签名权限：
     * 1. 若指定了接班人（targetReceiverIds 非空）：仅指定接班人本人可签（老王交班给小王，只有小王能签）；
     * 2. 若未指定接班人：同病区非交班人本人可签；
     * 3. 仅 SUBMITTED 状态允许签名。
     */
    private void fillSignPermission(ShiftHandoverVO vo, Long currentNurseId) {
        if (vo == null) return;
        Set<Long> targets = parseIdSet(vo.getTargetReceiverIds());
        boolean assigned = currentNurseId != null && !targets.isEmpty() && targets.contains(currentNurseId);
        vo.setAssignedToMe(assigned);
        if (!"SUBMITTED".equals(vo.getStatus())) {
            vo.setCanSign(false);
            return;
        }
        if (!targets.isEmpty()) {
            vo.setCanSign(assigned);
        } else {
            boolean isSubmitter = currentNurseId != null && currentNurseId.equals(vo.getSubmitBy());
            vo.setCanSign(currentNurseId != null && !isSubmitter);
        }
    }

    /**
     * 护士端待接班列表：近 7 天「已提交（待签名）」与「已确认」。
     * 待我签名排在最前，方便接班护士一眼看到需要自己签的班次。
     */
    public Map<String, Object> pendingForNurse(Long wardId) {
        List<ShiftHandoverVO> items = shiftHandoverMapper.selectPendingForNurse(
                TenantContext.getHospitalId(), wardId, LocalDate.now().minusDays(7));
        if (items == null) {
            items = Collections.emptyList();
        }
        Long myNurseId = resolveCurrentNurseId();
        int pending = 0;
        for (ShiftHandoverVO item : items) {
            enrichVO(item);
            fillSignPermission(item, myNurseId);
            if ("SUBMITTED".equals(item.getStatus()) && Boolean.TRUE.equals(item.getCanSign())) {
                pending++;
            }
        }
        // 需要我签名的排最前，其次待他人签名的，最后已确认的
        items.sort((a, b) -> {
            int sa = "SUBMITTED".equals(a.getStatus()) ? (Boolean.TRUE.equals(a.getCanSign()) ? 0 : 1) : 2;
            int sb = "SUBMITTED".equals(b.getStatus()) ? (Boolean.TRUE.equals(b.getCanSign()) ? 0 : 1) : 2;
            return Integer.compare(sa, sb);
        });

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("items", items);
        result.put("pendingCount", pending);
        return result;
    }

    public Map<String, Object> history(Long wardId, String status, int page, int size) {
        Long hospitalId = TenantContext.getHospitalId();
        String normStatus = isBlank(status) ? null : status;
        int safeSize = size <= 0 || size > 100 ? 20 : size;
        int safePage = page <= 0 ? 1 : page;
        int offset = (safePage - 1) * safeSize;

        long total = shiftHandoverMapper.countHistory(hospitalId, wardId, normStatus);
        List<ShiftHandoverVO> items = shiftHandoverMapper.selectHistoryPage(hospitalId, wardId, normStatus, offset, safeSize);
        if (items == null) {
            items = Collections.emptyList();
        }
        items.forEach(this::enrichVO);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("items", items);
        result.put("total", (int) total);
        return result;
    }

    private ShiftHandoverVO requireById(Long id) {
        ShiftHandoverVO vo = shiftHandoverMapper.selectDetailById(id);
        if (vo == null) {
            throw new BusinessException("交班记录不存在");
        }
        return enrichVO(vo);
    }

    private Long resolveHospitalId(Long wardId) {
        Long hospitalId = TenantContext.getHospitalId();
        if (hospitalId != null) {
            return hospitalId;
        }
        try {
            Ward ward = wardMapper.selectById(wardId);
            return ward == null ? null : ward.getHospitalId();
        } catch (Exception e) {
            return null;
        }
    }

    private String currentUserName() {
        Long userId = UserContext.getUserId();
        String role = UserContext.getRole();
        if (userId == null) {
            return "系统";
        }
        try {
            if ("ADMIN".equalsIgnoreCase(UserContext.getUserType())
                    || "SUPER_ADMIN".equals(role) || "HOSPITAL_ADMIN".equals(role)) {
                SysAdminUser admin = adminUserMapper.selectById(userId);
                return admin == null ? null : admin.getRealName();
            }
            Long nurseId = resolveCurrentNurseId();
            if (nurseId != null) {
                Nurse nurse = nurseMapper.selectById(nurseId);
                if (nurse != null) {
                    return nurse.getRealName();
                }
            }
            return "操作人#" + userId;
        } catch (Exception e) {
            return "操作人#" + userId;
        }
    }

    private ShiftHandoverVO enrichVO(ShiftHandoverVO vo) {
        vo.setShiftTypeLabel(shiftTypeLabel(vo.getShiftType()));
        vo.setStatusLabel(statusLabel(vo.getStatus()));
        vo.setStats(parseStats(vo.getStatsJson()));
        vo.setEditable("DRAFT".equals(vo.getStatus()));
        vo.setSubmittable("DRAFT".equals(vo.getStatus()));
        vo.setReopenable("SUBMITTED".equals(vo.getStatus()) || "LOCKED".equals(vo.getStatus()));
        return vo;
    }

    private static int safeInt(Long v) {
        return v == null ? 0 : v.intValue();
    }

    private static String normalizeShiftType(String type) {
        if (type == null || type.trim().isEmpty()) {
            return "NIGHT";
        }
        String u = type.trim().toUpperCase();
        switch (u) {
            case "DAY_7":
            case "NIGHT":
            case "DAY":
            case "SPLIT":
            case "MORNING":
            case "ELEVEN_7":
                return u;
            default:
                return "NIGHT";
        }
    }

    private static String shiftTypeLabel(String type) {
        if (type == null) return "夜班";
        switch (type.toUpperCase()) {
            case "DAY_7":    return "日七班 (07:30-19:30)";
            case "NIGHT":    return "夜班 (19:30-次日07:30)";
            case "DAY":      return "日班 (07:30-11:30 / 13:30-17:00)";
            case "SPLIT":    return "两头班 (16:30-22:30 / 次日05:30-07:30)";
            case "MORNING":  return "早班 (07:30-15:30)";
            case "ELEVEN_7": return "十一七 (11:30-19:30)";
            default:         return type;
        }
    }

    private static LocalDate parseDate(String date) {
        if (isBlank(date)) {
            return LocalDate.now();
        }
        try {
            return LocalDate.parse(date);
        } catch (Exception e) {
            throw new BusinessException("交班日期格式应为 yyyy-MM-dd");
        }
    }

    private static boolean isBlank(String s) {
        return s == null || s.trim().isEmpty();
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }

    /** stats_json 解析失败不影响主流程，前端按 null 处理即可 */
    @SuppressWarnings("unchecked")
    private static Map<String, Object> parseStats(String json) {
        if (isBlank(json)) {
            return null;
        }
        try {
            return (Map<String, Object>) JSON.parseObject(json, Map.class);
        } catch (Exception e) {
            return null;
        }
    }

    private static String statusLabel(String status) {
        if ("DRAFT".equals(status)) return "草稿";
        if ("SUBMITTED".equals(status)) return "已提交";
        if ("LOCKED".equals(status)) return "已锁定";
        if ("CONFIRMED".equals(status)) return "接班人已确认";
        return status;
    }
}
