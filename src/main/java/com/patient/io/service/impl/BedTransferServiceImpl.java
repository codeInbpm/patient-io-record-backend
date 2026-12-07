package com.patient.io.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.patient.io.common.BedNoComparator;
import com.patient.io.common.BusinessException;
import com.patient.io.common.TenantContext;
import com.patient.io.common.UserContext;
import com.patient.io.dto.BedTransferConfirmDTO;
import com.patient.io.dto.BedTransferDTO;
import com.patient.io.entity.*;
import com.patient.io.mapper.*;
import com.patient.io.service.AuditService;
import com.patient.io.service.BedTransferService;
import com.patient.io.vo.BedTransferOptionsVO;
import com.patient.io.vo.BedTransferRecordVO;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.BeanUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.stream.Collectors;

@Slf4j
@Service
public class BedTransferServiceImpl implements BedTransferService {

    private static final DateTimeFormatter DT_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private static final List<BedTransferOptionsVO.ReasonOption> PRESET_REASONS = Arrays.asList(
            reason("DOCTOR_ORDER", "医嘱调整床位"),
            reason("CONDITION_CHANGE", "病情变化需监护/抢救"),
            reason("INFECTION_ISOLATION", "感染隔离需要"),
            reason("PATIENT_REQUEST", "患者及家属需求"),
            reason("WARD_ADJUST", "病区床位统筹调整"),
            reason("OTHER", "其他")
    );

    private static final Map<String, String> REASON_LABEL_MAP = PRESET_REASONS.stream()
            .collect(Collectors.toMap(BedTransferOptionsVO.ReasonOption::getCode, BedTransferOptionsVO.ReasonOption::getLabel));

    @Autowired private PatientMapper patientMapper;
    @Autowired private BedMapper bedMapper;
    @Autowired private WardMapper wardMapper;
    @Autowired private SysUserMapper sysUserMapper;
    @Autowired private NurseMapper nurseMapper;
    @Autowired private NursePatientRelationMapper relationMapper;
    @Autowired private BedTransferRecordMapper transferRecordMapper;
    @Autowired private PatientDischargeLogMapper dischargeLogMapper;
    @Autowired private AlertAckMapper alertAckMapper;
    @Autowired private InfusionRecordMapper infusionRecordMapper;
    @Autowired private DailySummaryMapper dailySummaryMapper;
    @Autowired private AuditService auditService;

    private static BedTransferOptionsVO.ReasonOption reason(String code, String label) {
        BedTransferOptionsVO.ReasonOption opt = new BedTransferOptionsVO.ReasonOption();
        opt.setCode(code);
        opt.setLabel(label);
        return opt;
    }

    @Override
    public BedTransferOptionsVO getTransferOptions(Long patientId, Long targetWardId) {
        Patient patient = requireInHospitalPatient(patientId);
        boolean canCrossWard = checkTransferPermissionAndCrossWardCap(patient);

        Long resolvedTargetWardId = (targetWardId != null && canCrossWard)
                ? targetWardId
                : patient.getWardId();

        Ward currentWard = patient.getWardId() != null ? wardMapper.selectById(patient.getWardId()) : null;
        Ward targetWard = resolvedTargetWardId != null ? wardMapper.selectById(resolvedTargetWardId) : null;
        if (targetWard == null) {
            throw new BusinessException("目标病区不存在");
        }
        if (patient.getHospitalId() != null && targetWard.getHospitalId() != null
                && !Objects.equals(patient.getHospitalId(), targetWard.getHospitalId())) {
            throw new BusinessException(403, "无权跨院区查询床位");
        }

        BedTransferOptionsVO vo = new BedTransferOptionsVO();
        vo.setPatientId(patient.getId());
        vo.setPatientName(patient.getPatientName());
        vo.setHospitalNo(patient.getHospitalNo());
        vo.setCurrentWardId(patient.getWardId());
        vo.setCurrentWardName(currentWard != null ? currentWard.getWardName() : "");
        vo.setCurrentBedId(patient.getBedId());
        vo.setCurrentBedNo(patient.getBedNo());
        vo.setCanCrossWard(canCrossWard);
        vo.setTargetWardId(targetWard.getId());
        vo.setTargetWardName(targetWard.getWardName());
        vo.setReasons(PRESET_REASONS);

        // 可选病区列表
        List<Ward> wards;
        if (canCrossWard) {
            LambdaQueryWrapper<Ward> wq = new LambdaQueryWrapper<>();
            if (patient.getHospitalId() != null) {
                wq.eq(Ward::getHospitalId, patient.getHospitalId());
            }
            wq.and(w -> w.eq(Ward::getStatus, 1).or().isNull(Ward::getStatus));
            wq.orderByAsc(Ward::getSortOrder).orderByAsc(Ward::getId);
            wards = wardMapper.selectList(wq);
        } else {
            wards = currentWard != null ? Collections.singletonList(currentWard) : Collections.emptyList();
        }
        vo.setWards(wards.stream().map(w -> {
            BedTransferOptionsVO.WardOption opt = new BedTransferOptionsVO.WardOption();
            opt.setId(w.getId());
            opt.setWardName(w.getWardName());
            opt.setBuilding(w.getBuilding() != null ? w.getBuilding().trim() : "");
            opt.setDepartment(w.getDepartment());
            return opt;
        }).collect(Collectors.toList()));

        // 查询目标病区所有床位并按床号自然排序
        List<Bed> beds = bedMapper.selectList(new LambdaQueryWrapper<Bed>()
                .eq(Bed::getWardId, targetWard.getId()));
        beds.sort(Comparator
                .comparing((Bed b) -> b.getSortOrder() == null ? 0 : b.getSortOrder())
                .thenComparing(Bed::getBedNo, BedNoComparator.INSTANCE));

        // 预查目标病区在院患者与床位责任护士
        List<Patient> targetPatients = patientMapper.selectList(new LambdaQueryWrapper<Patient>()
                .eq(Patient::getWardId, targetWard.getId())
                .eq(Patient::getStatus, 1));
        Map<Long, Patient> bedOccupantMap = new HashMap<>();
        for (Patient tp : targetPatients) {
            if (tp.getBedId() != null) {
                bedOccupantMap.putIfAbsent(tp.getBedId(), tp);
            }
        }

        List<Long> bedIds = beds.stream().map(Bed::getId).collect(Collectors.toList());
        Map<Long, Long> bedDutyNurseIdMap = new HashMap<>();
        if (!bedIds.isEmpty()) {
            List<NursePatientRelation> rels = relationMapper.selectList(new LambdaQueryWrapper<NursePatientRelation>()
                    .in(NursePatientRelation::getBedId, bedIds)
                    .orderByDesc(NursePatientRelation::getId));
            for (NursePatientRelation r : rels) {
                if (r.getBedId() != null && r.getNurseId() != null) {
                    bedDutyNurseIdMap.putIfAbsent(r.getBedId(), r.getNurseId());
                }
            }
        }
        Map<Long, String> nurseNameMap = nurseMapper.selectList(null).stream()
                .collect(Collectors.toMap(Nurse::getId, Nurse::getRealName, (a, b) -> a));

        vo.setBeds(beds.stream().map(b -> {
            BedTransferOptionsVO.BedOption opt = new BedTransferOptionsVO.BedOption();
            opt.setId(b.getId());
            opt.setWardId(b.getWardId());
            opt.setRoomNo(b.getRoomNo());
            opt.setBedNo(b.getBedNo());
            int status = b.getStatus() == null ? 0 : b.getStatus();
            int enabled = b.getEnabled() == null ? 1 : b.getEnabled();
            boolean isCurrent = Objects.equals(b.getId(), patient.getBedId());

            Patient occupant = bedOccupantMap.get(b.getId());
            Long dutyNurseId = bedDutyNurseIdMap.get(b.getId());
            String dutyNurseName = dutyNurseId != null ? nurseNameMap.get(dutyNurseId) : null;
            boolean occupied = status == 1 || occupant != null;
            boolean requiresConfirm = occupied || dutyNurseId != null;

            opt.setStatus(occupied ? 1 : 0);
            opt.setEnabled(enabled);
            opt.setIsCurrent(isCurrent);
            // 只要已启用且非当前床位即可选中（空闲直接生效，占用/有责任护士需确认）
            opt.setSelectable(!isCurrent && enabled == 1);
            opt.setRequiresConfirm(requiresConfirm);
            if (occupant != null) {
                opt.setOccupantPatientId(occupant.getId());
                opt.setOccupantPatientName(occupant.getPatientName());
            }
            opt.setDutyNurseId(dutyNurseId);
            opt.setDutyNurseName(dutyNurseName);

            if (isCurrent) {
                opt.setStateLabel("当前床位");
            } else if (enabled == 0) {
                opt.setStateLabel("已停用");
            } else if (occupant != null) {
                opt.setStateLabel("需确认·" + occupant.getPatientName());
            } else if (occupied) {
                opt.setStateLabel("需确认·已占用");
            } else if (dutyNurseName != null) {
                opt.setStateLabel("需确认·" + dutyNurseName);
            } else {
                opt.setStateLabel("空闲");
            }
            return opt;
        }).collect(Collectors.toList()));

        return vo;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public BedTransferRecordVO submitTransfer(BedTransferDTO dto) {
        Patient patient = requireInHospitalPatient(dto.getPatientId());
        checkTransferPermissionAndCrossWardCap(patient);

        Long targetWardId = dto.getTargetWardId() != null ? dto.getTargetWardId() : patient.getWardId();
        boolean isCrossWard = !Objects.equals(targetWardId, patient.getWardId());

        Bed targetBed = bedMapper.selectById(dto.getTargetBedId());
        if (targetBed == null) {
            throw new BusinessException("目标床位不存在");
        }
        if (!Objects.equals(targetBed.getWardId(), targetWardId)) {
            throw new BusinessException("目标床位不属于所选病区");
        }
        if (Objects.equals(targetBed.getId(), patient.getBedId())) {
            throw new BusinessException("目标床位与当前床位相同，无需调床");
        }
        if (targetBed.getEnabled() != null && targetBed.getEnabled() == 0) {
            throw new BusinessException("目标床位已停用，不可选择");
        }

        Ward fromWard = patient.getWardId() != null ? wardMapper.selectById(patient.getWardId()) : null;
        Ward toWard = wardMapper.selectById(targetWardId);
        if (toWard == null) {
            throw new BusinessException("目标病区不存在");
        }
        if (patient.getHospitalId() != null && toWard.getHospitalId() != null
                && !Objects.equals(patient.getHospitalId(), toWard.getHospitalId())) {
            throw new BusinessException(403, "无权跨院区转科");
        }

        String reasonText = resolveReasonText(dto.getReasonCode(), dto.getReasonDetail());
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime effectiveTime = dto.getEffectiveTime() != null ? dto.getEffectiveTime() : now;
        boolean immediate = !effectiveTime.isAfter(now.plusMinutes(1));
        OperatorInfo op = resolveOperator();

        // 判断目标床位是否有在床患者或责任护士
        Patient occupant = patientMapper.selectOne(new LambdaQueryWrapper<Patient>()
                .eq(Patient::getBedId, targetBed.getId())
                .eq(Patient::getStatus, 1)
                .last("LIMIT 1"));
        Long targetDutyNurseId = resolveBedDutyNurseId(targetBed.getId(), occupant != null ? occupant.getId() : null);
        boolean bedOccupied = (targetBed.getStatus() != null && targetBed.getStatus() == 1) || occupant != null;
        boolean needsNurseConfirm = bedOccupied || targetDutyNurseId != null;

        BedTransferRecord record = new BedTransferRecord();
        record.setHospitalId(patient.getHospitalId());
        record.setPatientId(patient.getId());
        record.setPatientName(patient.getPatientName());
        record.setHospitalNo(patient.getHospitalNo());
        record.setFromWardId(patient.getWardId());
        record.setFromWardName(fromWard != null ? fromWard.getWardName() : "");
        record.setFromBedId(patient.getBedId());
        record.setFromBedNo(patient.getBedNo());
        record.setToWardId(targetWardId);
        record.setToWardName(toWard.getWardName());
        record.setToBedId(targetBed.getId());
        record.setToBedNo(targetBed.getBedNo());
        record.setTransferScope(isCrossWard ? "CROSS_WARD" : "SAME_WARD");
        record.setReasonCode(dto.getReasonCode().trim());
        record.setReasonText(reasonText);
        record.setEffectiveTime(effectiveTime);
        record.setOperatorId(op.id);
        record.setOperatorType(op.type);
        record.setOperatorName(op.name);
        record.setOperatorRole(op.role);

        if (needsNurseConfirm) {
            // 校验同一患者不重复发起待确认申请
            Long pendingPatientCount = transferRecordMapper.selectCount(new LambdaQueryWrapper<BedTransferRecord>()
                    .eq(BedTransferRecord::getPatientId, patient.getId())
                    .in(BedTransferRecord::getStatus, Arrays.asList("PENDING", "PENDING_CONFIRM")));
            if (pendingPatientCount != null && pendingPatientCount > 0) {
                throw new BusinessException("该患者已有待处理或待确认的转科/调床申请，请勿重复提交");
            }
            record.setStatus("PENDING_CONFIRM");
            record.setConfirmNurseId(targetDutyNurseId);
            if (targetDutyNurseId != null) {
                Nurse n = nurseMapper.selectById(targetDutyNurseId);
                record.setConfirmNurseName(n != null ? n.getRealName() : null);
            }
            transferRecordMapper.insert(record);

            String auditDetail = String.format(
                    "发起待确认转科申请 操作人:%s(%s) 住院号:%s 患者:%s %s(%s) -> %s(%s) 目标责任护士:%s 原因:%s",
                    op.name, op.role, patient.getHospitalNo(), patient.getPatientName(),
                    record.getFromBedNo(), record.getFromWardName(),
                    record.getToBedNo(), record.getToWardName(),
                    record.getConfirmNurseName() != null ? record.getConfirmNurseName() : "未指定",
                    reasonText);
            auditService.success("BED_TRANSFER_PENDING_CONFIRM", "PATIENT", String.valueOf(patient.getId()), auditDetail);

            BedTransferRecordVO vo = toVO(record);
            vo.setMessage(record.getConfirmNurseName() != null
                    ? "已发送申请，待目标床责任护士（" + record.getConfirmNurseName() + "）确认"
                    : "目标床位有在床患者，已提交待目标病区护士确认");
            return vo;
        }

        if (immediate) {
            applyTransferAtomically(patient, targetBed, fromWard, toWard, op.name, now);
            record.setStatus("APPLIED");
            record.setAppliedTime(now);
            transferRecordMapper.insert(record);

            String auditDetail = String.format(
                    "操作人:%s(%s) 住院号:%s 患者:%s 原床号:%s(%s) -> 新床号:%s(%s) 原因:%s",
                    op.name, op.role, patient.getHospitalNo(), patient.getPatientName(),
                    record.getFromBedNo(), record.getFromWardName(),
                    record.getToBedNo(), record.getToWardName(), reasonText);
            auditService.success("BED_TRANSFER", "PATIENT", String.valueOf(patient.getId()), auditDetail);

            BedTransferRecordVO vo = toVO(record);
            vo.setMessage("已调至 " + targetBed.getBedNo());
            return vo;
        } else {
            Long pendingBedCount = transferRecordMapper.selectCount(new LambdaQueryWrapper<BedTransferRecord>()
                    .eq(BedTransferRecord::getToBedId, targetBed.getId())
                    .in(BedTransferRecord::getStatus, Arrays.asList("PENDING", "PENDING_CONFIRM")));
            if (pendingBedCount != null && pendingBedCount > 0) {
                throw new BusinessException("目标床位已有待生效的调床预约，请更换床位");
            }
            Long pendingPatientCount = transferRecordMapper.selectCount(new LambdaQueryWrapper<BedTransferRecord>()
                    .eq(BedTransferRecord::getPatientId, patient.getId())
                    .in(BedTransferRecord::getStatus, Arrays.asList("PENDING", "PENDING_CONFIRM")));
            if (pendingPatientCount != null && pendingPatientCount > 0) {
                throw new BusinessException("该患者已有待生效的转科/调床预约，请勿重复提交");
            }

            record.setStatus("PENDING");
            transferRecordMapper.insert(record);

            String auditDetail = String.format(
                    "预约调床 操作人:%s(%s) 住院号:%s 患者:%s 原床号:%s -> 新床号:%s 预计生效:%s 原因:%s",
                    op.name, op.role, patient.getHospitalNo(), patient.getPatientName(),
                    record.getFromBedNo(), record.getToBedNo(), effectiveTime.format(DT_FMT), reasonText);
            auditService.success("BED_TRANSFER_SCHEDULED", "PATIENT", String.valueOf(patient.getId()), auditDetail);

            BedTransferRecordVO vo = toVO(record);
            vo.setMessage("已预约于 " + effectiveTime.format(DT_FMT) + " 调至 " + targetBed.getBedNo());
            return vo;
        }
    }

    @Override
    public List<BedTransferRecordVO> listPendingConfirm(Long wardId) {
        if (wardId == null) {
            return Collections.emptyList();
        }
        Long myNurseId = resolveCurrentNurseId();
        String role = UserContext.getRole();
        boolean isHeadOrAdmin = "HEAD_NURSE".equals(role) || "HOSPITAL_ADMIN".equals(role) || "SUPER_ADMIN".equals(role);

        List<BedTransferRecord> list = transferRecordMapper.selectList(
                new LambdaQueryWrapper<BedTransferRecord>()
                        .eq(BedTransferRecord::getToWardId, wardId)
                        .eq(BedTransferRecord::getStatus, "PENDING_CONFIRM")
                        .orderByDesc(BedTransferRecord::getId));

        return list.stream().map(r -> {
            BedTransferRecordVO vo = toVO(r);
            boolean forMe = isHeadOrAdmin
                    || (myNurseId != null && (r.getConfirmNurseId() == null || Objects.equals(myNurseId, r.getConfirmNurseId())));
            vo.setIsForMe(forMe);
            return vo;
        }).collect(Collectors.toList());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public BedTransferRecordVO confirmTransfer(Long transferId, BedTransferConfirmDTO dto) {
        BedTransferRecord rec = transferRecordMapper.selectById(transferId);
        if (rec == null || !"PENDING_CONFIRM".equals(rec.getStatus())) {
            throw new BusinessException("该转科申请不存在或已处理");
        }

        String role = UserContext.getRole();
        boolean isHeadOrAdmin = "HEAD_NURSE".equals(role) || "HOSPITAL_ADMIN".equals(role) || "SUPER_ADMIN".equals(role);
        Long myNurseId = resolveCurrentNurseId();
        if (!isHeadOrAdmin) {
            if (!"NURSE".equals(role) || myNurseId == null) {
                throw new BusinessException(403, "无权确认转科申请");
            }
            if (rec.getConfirmNurseId() != null && !Objects.equals(myNurseId, rec.getConfirmNurseId())) {
                throw new BusinessException(403, "该申请需由目标床位责任护士（" + rec.getConfirmNurseName() + "）确认");
            }
        }

        Patient incomingPatient = requireInHospitalPatient(rec.getPatientId());
        Ward fromWard = rec.getFromWardId() != null ? wardMapper.selectById(rec.getFromWardId()) : null;
        Ward toWard = wardMapper.selectById(rec.getToWardId());
        if (toWard == null) {
            throw new BusinessException("目标病区不存在");
        }
        OperatorInfo op = resolveOperator();
        LocalDateTime now = LocalDateTime.now();

        String mode = dto.getActionMode().trim().toUpperCase();
        if ("MOVE_OCCUPANT".equals(mode)) {
            if (dto.getMoveOccupantToBedId() == null) {
                throw new BusinessException("请选择目标床位原患者移动到的新空床");
            }
            Bed targetBed = bedMapper.selectById(rec.getToBedId());
            if (targetBed == null || (targetBed.getEnabled() != null && targetBed.getEnabled() == 0)) {
                throw new BusinessException("原目标床位不存在或已停用");
            }
            // 先把目标床原在床患者移走
            Patient occupant = patientMapper.selectOne(new LambdaQueryWrapper<Patient>()
                    .eq(Patient::getBedId, targetBed.getId())
                    .eq(Patient::getStatus, 1)
                    .last("LIMIT 1"));
            if (occupant != null) {
                Bed moveBed = bedMapper.selectById(dto.getMoveOccupantToBedId());
                if (moveBed == null || !Objects.equals(moveBed.getWardId(), rec.getToWardId())) {
                    throw new BusinessException("原患者移动的目标床位不属于当前病区");
                }
                if (moveBed.getEnabled() != null && moveBed.getEnabled() == 0) {
                    throw new BusinessException("原患者移动的目标床位已停用");
                }
                if (Objects.equals(moveBed.getId(), targetBed.getId())) {
                    throw new BusinessException("不能移动到原床位");
                }
                applyTransferAtomically(occupant, moveBed, toWard, toWard, op.name, now);
                rec.setDisplacedPatientId(occupant.getId());
                rec.setDisplacedToBedId(moveBed.getId());
                rec.setDisplacedToBedNo(moveBed.getBedNo());
            } else {
                // 若无在床患者但床位状态仍为占用，重置为空床后落入
                bedMapper.update(null, new LambdaUpdateWrapper<Bed>()
                        .eq(Bed::getId, targetBed.getId())
                        .set(Bed::getStatus, 0));
            }
            // 再将转科申请病人落入目标床位
            applyTransferAtomically(incomingPatient, targetBed, fromWard, toWard, op.name, now);
        } else if ("REASSIGN_TARGET".equals(mode)) {
            if (dto.getReassignToBedId() == null) {
                throw new BusinessException("请选择改派的空闲床位");
            }
            Bed reassignBed = bedMapper.selectById(dto.getReassignToBedId());
            if (reassignBed == null || !Objects.equals(reassignBed.getWardId(), rec.getToWardId())) {
                throw new BusinessException("改派床位不属于当前病区");
            }
            if (reassignBed.getEnabled() != null && reassignBed.getEnabled() == 0) {
                throw new BusinessException("改派床位已停用");
            }
            applyTransferAtomically(incomingPatient, reassignBed, fromWard, toWard, op.name, now);
            rec.setToBedId(reassignBed.getId());
            rec.setToBedNo(reassignBed.getBedNo());
        } else {
            throw new BusinessException("无效的确认处理方式");
        }

        rec.setStatus("APPLIED");
        rec.setAppliedTime(now);
        transferRecordMapper.updateById(rec);

        auditService.success("BED_TRANSFER_CONFIRMED", "PATIENT", String.valueOf(incomingPatient.getId()),
                String.format("责任护士确认接收:%s 住院号:%s %s -> %s(%s) 模式:%s",
                        op.name, incomingPatient.getHospitalNo(), rec.getFromBedNo(),
                        rec.getToWardName(), rec.getToBedNo(), mode));

        BedTransferRecordVO vo = toVO(rec);
        vo.setMessage("已确认接收至 " + rec.getToBedNo());
        return vo;
    }

    @Override
    public List<BedTransferRecordVO> listByPatient(Long patientId) {
        Patient patient = patientMapper.selectById(patientId);
        if (patient == null) {
            throw new BusinessException("患者不存在");
        }
        Long hospitalId = TenantContext.getHospitalId();
        if (hospitalId != null && patient.getHospitalId() != null && !Objects.equals(hospitalId, patient.getHospitalId())) {
            throw new BusinessException(403, "无权查看其他医院患者的调床记录");
        }
        List<BedTransferRecord> list = transferRecordMapper.selectList(
                new LambdaQueryWrapper<BedTransferRecord>()
                        .eq(BedTransferRecord::getPatientId, patientId)
                        .orderByDesc(BedTransferRecord::getId));
        return list.stream().map(this::toVO).collect(Collectors.toList());
    }

    @Override
    public void executeDuePendingTransfers() {
        LocalDateTime now = LocalDateTime.now();
        List<BedTransferRecord> dueList = transferRecordMapper.selectList(
                new LambdaQueryWrapper<BedTransferRecord>()
                        .eq(BedTransferRecord::getStatus, "PENDING")
                        .le(BedTransferRecord::getEffectiveTime, now)
                        .orderByAsc(BedTransferRecord::getEffectiveTime)
                        .orderByAsc(BedTransferRecord::getId));
        for (BedTransferRecord rec : dueList) {
            try {
                executeSinglePending(rec, now);
            } catch (Exception e) {
                log.error("执行预约调床失败 transferId={}", rec.getId(), e);
            }
        }
    }

    @Transactional(rollbackFor = Exception.class)
    protected void executeSinglePending(BedTransferRecord rec, LocalDateTime now) {
        Patient patient = patientMapper.selectById(rec.getPatientId());
        if (patient == null || !Integer.valueOf(1).equals(patient.getStatus())) {
            markPendingFailed(rec, "患者已出院或档案不存在");
            return;
        }
        Bed targetBed = bedMapper.selectById(rec.getToBedId());
        if (targetBed == null || (targetBed.getEnabled() != null && targetBed.getEnabled() == 0)
                || (targetBed.getStatus() != null && targetBed.getStatus() == 1)) {
            markPendingFailed(rec, "到期执行时目标床位已被占用或停用");
            return;
        }
        Ward fromWard = rec.getFromWardId() != null ? wardMapper.selectById(rec.getFromWardId()) : null;
        Ward toWard = rec.getToWardId() != null ? wardMapper.selectById(rec.getToWardId()) : null;
        try {
            applyTransferAtomically(patient, targetBed, fromWard, toWard, rec.getOperatorName(), now);
            rec.setStatus("APPLIED");
            rec.setAppliedTime(now);
            transferRecordMapper.updateById(rec);
            auditService.success("BED_TRANSFER_APPLIED", "PATIENT", String.valueOf(patient.getId()),
                    String.format("预约调床生效 住院号:%s %s -> %s",
                            patient.getHospitalNo(), rec.getFromBedNo(), rec.getToBedNo()));
        } catch (BusinessException ex) {
            markPendingFailed(rec, ex.getMessage());
        }
    }

    private void markPendingFailed(BedTransferRecord rec, String reason) {
        rec.setStatus("FAILED");
        rec.setFailReason(reason);
        transferRecordMapper.updateById(rec);
        auditService.fail("BED_TRANSFER_FAILED", "PATIENT", String.valueOf(rec.getPatientId()),
                "预约调床失败 住院号:" + rec.getHospitalNo() + " 原因:" + reason);
    }

    private void applyTransferAtomically(Patient patient, Bed targetBed, Ward fromWard, Ward toWard,
                                         String operatorName, LocalDateTime now) {
        // 1. 乐观/原子占用目标床位（防止并发冲突）
        int occupiedRows = bedMapper.update(null, new LambdaUpdateWrapper<Bed>()
                .eq(Bed::getId, targetBed.getId())
                .eq(Bed::getStatus, 0)
                .and(w -> w.eq(Bed::getEnabled, 1).or().isNull(Bed::getEnabled))
                .set(Bed::getStatus, 1));
        if (occupiedRows <= 0) {
            throw new BusinessException("目标床位【" + targetBed.getBedNo() + "】已被占用或停用，请刷新后重试");
        }

        // 2. 释放原床位
        Long oldBedId = patient.getBedId();
        String oldBedNo = patient.getBedNo();
        Long oldWardId = patient.getWardId();
        boolean crossWard = !Objects.equals(oldWardId, targetBed.getWardId());
        if (oldBedId != null && !Objects.equals(oldBedId, targetBed.getId())) {
            bedMapper.update(null, new LambdaUpdateWrapper<Bed>()
                    .eq(Bed::getId, oldBedId)
                    .set(Bed::getStatus, 0));
        }

        // 3. 查询原床责任护士（跨病区转出归档留痕用）
        Long oldDutyNurseId = crossWard ? resolveBedDutyNurseId(oldBedId, patient.getId()) : null;
        Nurse oldDutyNurse = oldDutyNurseId != null ? nurseMapper.selectById(oldDutyNurseId) : null;

        // 4. 更新患者当前病区与床位；若跨病区则标记为“他科转入”并记录原科室
        patient.setWardId(targetBed.getWardId());
        patient.setBedId(targetBed.getId());
        patient.setBedNo(targetBed.getBedNo());
        if (crossWard) {
            patient.setAdmissionType("TRANSFER_IN");
            patient.setSourceWardId(oldWardId);
            patient.setSourceWardName(fromWard != null ? fromWard.getWardName() : "");
        }
        patientMapper.updateById(patient);

        // 5. 责任护士管辖关系 & 告警/补液/今日汇总归属迁移
        if (!crossWard) {
            if (oldBedId != null) {
                relationMapper.update(null, new LambdaUpdateWrapper<NursePatientRelation>()
                        .eq(NursePatientRelation::getBedId, oldBedId)
                        .set(NursePatientRelation::getBedId, targetBed.getId()));
            }
            relationMapper.update(null, new LambdaUpdateWrapper<NursePatientRelation>()
                    .eq(NursePatientRelation::getPatientId, patient.getId())
                    .set(NursePatientRelation::getBedId, targetBed.getId()));
        } else {
            relationMapper.delete(new LambdaQueryWrapper<NursePatientRelation>()
                    .eq(NursePatientRelation::getPatientId, patient.getId()));
            if (oldBedId != null) {
                relationMapper.delete(new LambdaQueryWrapper<NursePatientRelation>()
                        .eq(NursePatientRelation::getBedId, oldBedId));
            }

            alertAckMapper.update(null, new LambdaUpdateWrapper<AlertAck>()
                    .eq(AlertAck::getPatientId, patient.getId())
                    .ne(AlertAck::getStatus, "CLOSED")
                    .set(AlertAck::getWardId, targetBed.getWardId()));

            infusionRecordMapper.update(null, new LambdaUpdateWrapper<InfusionRecord>()
                    .eq(InfusionRecord::getPatientId, patient.getId())
                    .eq(InfusionRecord::getStatus, "INFUSING")
                    .set(InfusionRecord::getWardId, targetBed.getWardId()));

            dailySummaryMapper.update(null, new LambdaUpdateWrapper<DailySummary>()
                    .eq(DailySummary::getPatientId, patient.getId())
                    .eq(DailySummary::getRecordDate, now.toLocalDate())
                    .set(DailySummary::getWardId, targetBed.getWardId()));

            // 6. 原病区出区列表中保留“已转科至***”只读留痕记录
            PatientDischargeLog transferOutLog = new PatientDischargeLog();
            transferOutLog.setHospitalId(patient.getHospitalId());
            transferOutLog.setPatientId(patient.getId());
            transferOutLog.setPatientName(patient.getPatientName());
            transferOutLog.setHospitalNo(patient.getHospitalNo());
            transferOutLog.setGender(patient.getGender());
            transferOutLog.setAge(patient.getAge());
            transferOutLog.setWardId(oldWardId);
            transferOutLog.setWardName(fromWard != null ? fromWard.getWardName() : "");
            transferOutLog.setBedNo(oldBedNo);
            transferOutLog.setDiagnosis(patient.getDiagnosis());
            transferOutLog.setAdmissionType(patient.getAdmissionType());
            transferOutLog.setSourceWardName(patient.getSourceWardName());
            transferOutLog.setDischargeType("TRANSFERRED_OUT");
            transferOutLog.setToWardId(targetBed.getWardId());
            transferOutLog.setToWardName(toWard != null ? toWard.getWardName() : "");
            transferOutLog.setToBedNo(targetBed.getBedNo());
            transferOutLog.setDutyNurseId(oldDutyNurseId);
            transferOutLog.setDutyNurseName(oldDutyNurse != null ? oldDutyNurse.getRealName() : null);
            transferOutLog.setOperatorName(operatorName);
            transferOutLog.setDischargeTime(now);
            dischargeLogMapper.insert(transferOutLog);
        }
    }

    private Long resolveBedDutyNurseId(Long bedId, Long patientId) {
        if (bedId == null && patientId == null) {
            return null;
        }
        LambdaQueryWrapper<NursePatientRelation> rw = new LambdaQueryWrapper<>();
        rw.and(w -> {
            if (patientId != null && bedId != null) {
                w.eq(NursePatientRelation::getPatientId, patientId).or().eq(NursePatientRelation::getBedId, bedId);
            } else if (bedId != null) {
                w.eq(NursePatientRelation::getBedId, bedId);
            } else {
                w.eq(NursePatientRelation::getPatientId, patientId);
            }
        }).orderByDesc(NursePatientRelation::getId).last("LIMIT 1");
        NursePatientRelation rel = relationMapper.selectOne(rw);
        return rel != null ? rel.getNurseId() : null;
    }

    private Long resolveCurrentNurseId() {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            return null;
        }
        SysUser user = sysUserMapper.selectById(userId);
        return user != null ? user.getBindRefId() : null;
    }

    private Patient requireInHospitalPatient(Long patientId) {
        Patient patient = patientMapper.selectById(patientId);
        if (patient == null) {
            throw new BusinessException("患者档案不存在");
        }
        if (!Integer.valueOf(1).equals(patient.getStatus())) {
            throw new BusinessException("仅在院患者支持调床/转科操作");
        }
        Long hospitalId = TenantContext.getHospitalId();
        if (hospitalId != null && patient.getHospitalId() != null
                && !Objects.equals(hospitalId, patient.getHospitalId())) {
            throw new BusinessException(403, "无权操作其他医院的患者");
        }
        return patient;
    }

    private boolean checkTransferPermissionAndCrossWardCap(Patient patient) {
        String role = UserContext.getRole();
        if ("HEAD_NURSE".equals(role) || "HOSPITAL_ADMIN".equals(role) || "SUPER_ADMIN".equals(role)) {
            return true;
        }
        if ("NURSE".equals(role)) {
            Long nurseId = resolveCurrentNurseId();
            if (nurseId == null) {
                throw new BusinessException(403, "未绑定护士档案，无权执行调床");
            }
            Long dutyNurseId = resolveBedDutyNurseId(patient.getBedId(), patient.getId());
            if (!Objects.equals(nurseId, dutyNurseId)) {
                throw new BusinessException(403, "您不是该床位的当班责任护士，无权执行调床");
            }
            return true;
        }
        throw new BusinessException(403, "无权执行调床操作");
    }

    private String resolveReasonText(String reasonCode, String reasonDetail) {
        String code = reasonCode == null ? "" : reasonCode.trim().toUpperCase();
        String baseLabel = REASON_LABEL_MAP.get(code);
        if (baseLabel == null) {
            throw new BusinessException("无效的调床原因");
        }
        String detail = reasonDetail == null ? "" : reasonDetail.trim();
        if ("OTHER".equals(code)) {
            if (detail.isEmpty()) {
                throw new BusinessException("选择“其他”时请填写具体调床原因");
            }
            return "其他：" + detail;
        }
        return detail.isEmpty() ? baseLabel : (baseLabel + "（" + detail + "）");
    }

    private OperatorInfo resolveOperator() {
        OperatorInfo info = new OperatorInfo();
        info.id = UserContext.getUserId();
        info.type = UserContext.getUserType();
        info.role = UserContext.getRole();
        info.name = info.role;
        if (info.id != null) {
            SysUser user = sysUserMapper.selectById(info.id);
            if (user != null) {
                if (user.getBindRefId() != null) {
                    Nurse nurse = nurseMapper.selectById(user.getBindRefId());
                    if (nurse != null && nurse.getRealName() != null) {
                        info.name = nurse.getRealName();
                        return info;
                    }
                }
                if (user.getNickname() != null && !user.getNickname().isEmpty()) {
                    info.name = user.getNickname();
                }
            }
        }
        return info;
    }

    private BedTransferRecordVO toVO(BedTransferRecord r) {
        BedTransferRecordVO vo = new BedTransferRecordVO();
        BeanUtils.copyProperties(r, vo);
        return vo;
    }

    private static class OperatorInfo {
        Long id;
        String type;
        String role;
        String name;
    }
}
