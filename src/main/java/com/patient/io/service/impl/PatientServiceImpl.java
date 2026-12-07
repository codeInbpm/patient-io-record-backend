package com.patient.io.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.patient.io.common.BedNoComparator;
import com.patient.io.common.BusinessException;
import com.patient.io.common.DictDefaults;
import com.patient.io.common.ScopeContext;
import com.patient.io.common.SimpleExcelExporter;
import com.patient.io.common.SimpleExcelReader;
import com.patient.io.common.TenantContext;
import com.patient.io.common.UserContext;
import com.patient.io.dto.NurseAssignDTO;
import com.patient.io.dto.PatientCreateDTO;
import com.patient.io.dto.PatientUpdateDTO;
import com.patient.io.entity.*;
import com.patient.io.mapper.*;
import com.patient.io.service.DictService;
import com.patient.io.service.PatientService;
import com.patient.io.vo.DictItemVO;
import com.patient.io.vo.DischargedPatientVO;
import com.patient.io.vo.PatientImportResultVO;
import com.patient.io.vo.PatientVO;
import org.springframework.beans.BeanUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.*;
import java.util.stream.Collectors;

@Service
public class PatientServiceImpl extends ServiceImpl<PatientMapper, Patient> implements PatientService {

    @Autowired
    private WardMapper wardMapper;

    @Autowired
    private BedMapper bedMapper;

    @Autowired
    private NurseMapper nurseMapper;

    @Autowired
    private NursePatientRelationMapper relationMapper;

    @Autowired
    private DailySummaryMapper dailySummaryMapper;

    @Autowired
    private OutputRecordMapper outputRecordMapper;

    @Autowired
    private IntakeRecordMapper intakeRecordMapper;

    @Autowired
    private SysUserMapper userMapper;

    @Autowired
    private DictService dictService;

    @Autowired
    private PatientDischargeLogMapper dischargeLogMapper;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public PatientVO createPatient(PatientCreateDTO createDTO) {
        String currentRole = UserContext.getRole();
        if (!"NURSE".equals(currentRole) && !"HEAD_NURSE".equals(currentRole) && !"SUPER_ADMIN".equals(currentRole) && !"HOSPITAL_ADMIN".equals(currentRole)) {
            throw new BusinessException(403, "无创建病患档案权限");
        }

        Ward ward = wardMapper.selectById(createDTO.getWardId());
        if (ward == null) {
            throw new BusinessException("指定病房不存在");
        }

        Bed bed = bedMapper.selectById(createDTO.getBedId());
        if (bed == null || !bed.getWardId().equals(createDTO.getWardId())) {
            throw new BusinessException("床位不存在或与病房不匹配");
        }
        if (bed.getStatus() == 1) {
            throw new BusinessException("该床位已被占用，请先选择其他空床");
        }

        // 检查住院号是否重复
        LambdaQueryWrapper<Patient> checkWrapper = new LambdaQueryWrapper<>();
        checkWrapper.eq(Patient::getHospitalNo, createDTO.getHospitalNo().trim());
        if (count(checkWrapper) > 0) {
            throw new BusinessException("该住院号已存在");
        }

        Patient patient = new Patient();
        BeanUtils.copyProperties(createDTO, patient);
        patient.setBedNo(bed.getBedNo());
        patient.setStatus(1); // 在院
        if (patient.getPatientType() == null) {
            patient.setPatientType("ADULT");
        }
        if (patient.getNeedIoRecord() == null) {
            patient.setNeedIoRecord(1);
        }
        if (patient.getAdmissionType() == null) {
            patient.setAdmissionType("ROUTINE");
        }
        if (patient.getNursingLevel() == null) {
            patient.setNursingLevel("LEVEL_2");
        }
        normalizeLevel1Flags(patient);
        save(patient);

        // 将床位标记为占用
        bed.setStatus(1);
        bedMapper.updateById(bed);

        return convertToVO(patient, ward.getWardName(), null, null);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public PatientVO updatePatient(PatientUpdateDTO updateDTO) {
        String currentRole = UserContext.getRole();
        if (!"NURSE".equals(currentRole) && !"HEAD_NURSE".equals(currentRole) && !"SUPER_ADMIN".equals(currentRole) && !"HOSPITAL_ADMIN".equals(currentRole)) {
            throw new BusinessException(403, "无修改病患档案权限");
        }

        Patient patient = getById(updateDTO.getId());
        if (patient == null) {
            throw new BusinessException("病患档案不存在");
        }

        // 校验住院号是否与其他在院病患重复（排除自己）
        LambdaQueryWrapper<Patient> checkWrapper = new LambdaQueryWrapper<>();
        checkWrapper.eq(Patient::getHospitalNo, updateDTO.getHospitalNo().trim())
                    .ne(Patient::getId, updateDTO.getId());
        if (count(checkWrapper) > 0) {
            throw new BusinessException("该住院号已被其他患者使用，不可重复");
        }

        // 处理床位变更（如换床或换病区）
        Long oldBedId = patient.getBedId();
        Long newBedId = updateDTO.getBedId();
        if (newBedId != null && !newBedId.equals(oldBedId)) {
            Bed newBed = bedMapper.selectById(newBedId);
            if (newBed == null) {
                throw new BusinessException("指定新床位不存在");
            }
            if (newBed.getStatus() == 1) {
                throw new BusinessException("新床位【" + newBed.getBedNo() + "】已被其他患者占用，无法调整");
            }
            // 释放原床位
            if (oldBedId != null) {
                Bed oldBed = bedMapper.selectById(oldBedId);
                if (oldBed != null) {
                    oldBed.setStatus(0);
                    bedMapper.updateById(oldBed);
                }
            }
            // 占用新床位
            newBed.setStatus(1);
            bedMapper.updateById(newBed);

            patient.setBedId(newBed.getId());
            patient.setBedNo(newBed.getBedNo());
            patient.setWardId(newBed.getWardId());

            // 同步更新护士分配记录关联的床位与病区
            LambdaUpdateWrapper<NursePatientRelation> relUpdate = new LambdaUpdateWrapper<>();
            relUpdate.eq(NursePatientRelation::getPatientId, patient.getId())
                     .set(NursePatientRelation::getBedId, newBed.getId())
                     .set(NursePatientRelation::getWardId, newBed.getWardId());
            relationMapper.update(null, relUpdate);
        }

        // 更新基本信息
        patient.setPatientName(updateDTO.getPatientName().trim());
        patient.setHospitalNo(updateDTO.getHospitalNo().trim());
        if (updateDTO.getGender() != null) patient.setGender(updateDTO.getGender());
        if (updateDTO.getAge() != null) patient.setAge(updateDTO.getAge());
        if (updateDTO.getWeight() != null) patient.setWeight(updateDTO.getWeight());
        if (updateDTO.getPatientType() != null) patient.setPatientType(updateDTO.getPatientType());
        if (updateDTO.getAdmissionType() != null) patient.setAdmissionType(updateDTO.getAdmissionType());
        if (updateDTO.getNursingLevel() != null) patient.setNursingLevel(updateDTO.getNursingLevel());
        if (updateDTO.getEcgMonitoring() != null) patient.setEcgMonitoring(updateDTO.getEcgMonitoring());
        if (updateDTO.getSeriouslyIll() != null) patient.setSeriouslyIll(updateDTO.getSeriouslyIll());
        if (updateDTO.getCriticallyIll() != null) patient.setCriticallyIll(updateDTO.getCriticallyIll());
        normalizeLevel1Flags(patient);
        if (updateDTO.getNeedIoRecord() != null) patient.setNeedIoRecord(updateDTO.getNeedIoRecord());
        if (updateDTO.getDrainageTubes() != null) patient.setDrainageTubes(updateDTO.getDrainageTubes());
        if (updateDTO.getAdmissionDate() != null) patient.setAdmissionDate(updateDTO.getAdmissionDate());
        if (updateDTO.getDiagnosis() != null) patient.setDiagnosis(updateDTO.getDiagnosis());

        updateById(patient);

        Ward ward = wardMapper.selectById(patient.getWardId());
        String wardName = ward != null ? ward.getWardName() : "";
        return convertToVO(patient, wardName, null, null);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void assignNurseToPatient(NurseAssignDTO assignDTO) {
        String currentRole = UserContext.getRole();
        if (!"HEAD_NURSE".equals(currentRole) && !"SUPER_ADMIN".equals(currentRole) && !"HOSPITAL_ADMIN".equals(currentRole)) {
            throw new BusinessException(403, "只有护士长或系统管理员拥有分配责任护士权限");
        }

        Patient patient = getById(assignDTO.getPatientId());
        if (patient == null) {
            throw new BusinessException("病人不存在");
        }

        Nurse nurse = nurseMapper.selectById(assignDTO.getNurseId());
        if (nurse == null || nurse.getStatus() == 0) {
            throw new BusinessException("被分配护士不存在或已离职");
        }

        // 删除已有分配，更新为新分配
        LambdaQueryWrapper<NursePatientRelation> delWrapper = new LambdaQueryWrapper<>();
        delWrapper.eq(NursePatientRelation::getPatientId, patient.getId());
        relationMapper.delete(delWrapper);

        NursePatientRelation rel = new NursePatientRelation();
        rel.setNurseId(nurse.getId());
        rel.setWardId(patient.getWardId());
        rel.setPatientId(patient.getId());
        rel.setBedId(patient.getBedId());
        rel.setAssignBy(UserContext.getUserId());
        relationMapper.insert(rel);
    }

    @Override
    public List<PatientVO> listPatientsForCurrentRole(Long wardId) {
        return listPatientsForCurrentRole(wardId, false);
    }

    @Override
    public List<PatientVO> listPatientsForCurrentRole(Long wardId, Boolean myOnly) {
        String role = UserContext.getRole();
        Long userId = UserContext.getUserId();

        List<Patient> patients = new ArrayList<>();

        // 数据范围：非 SELF 的账号按范围取数；WARD 范围未指定病区时自动收窄到授权病区，
        // 避免护士长不选病区就拿到全院患者（旧实现正是这个口子）。
        java.util.List<Long> scopeWards = com.patient.io.common.ScopeContext.getWardIds();
        boolean wardScoped = com.patient.io.common.ScopeContext.WARD
                .equals(com.patient.io.common.ScopeContext.getScope())
                && scopeWards != null && !scopeWards.isEmpty();

        if (!com.patient.io.common.ScopeContext.SELF.equals(com.patient.io.common.ScopeContext.getScope())
                || "HEAD_NURSE".equals(role) || "SUPER_ADMIN".equals(role) || "HOSPITAL_ADMIN".equals(role)) {
            // 护士长与管理员：按病区查看在院病人
            LambdaQueryWrapper<Patient> wrapper = new LambdaQueryWrapper<>();
            if (wardId != null) {
                wrapper.eq(Patient::getWardId, wardId);
            } else if (wardScoped) {
                wrapper.in(Patient::getWardId, scopeWards);
            }
            wrapper.eq(Patient::getStatus, 1)
                   .orderByAsc(Patient::getBedNo);
            patients = list(wrapper);
        } else if ("NURSE".equals(role)) {
            // 普通护士：不做查询限制，支持查看所有在院病患！
            // 只有当显式指定 myOnly=true 时，才过滤为分配给自己的病患
            if (Boolean.TRUE.equals(myOnly)) {
                SysUser user = userMapper.selectById(userId);
                if (user == null || user.getBindRefId() == null) {
                    return new ArrayList<>();
                }
                Long nurseId = user.getBindRefId();

                LambdaQueryWrapper<NursePatientRelation> relWrapper = new LambdaQueryWrapper<>();
                relWrapper.eq(NursePatientRelation::getNurseId, nurseId);
                List<NursePatientRelation> relations = relationMapper.selectList(relWrapper);

                if (relations.isEmpty()) {
                    return new ArrayList<>();
                }

                Set<Long> patientIds = relations.stream().map(NursePatientRelation::getPatientId).filter(id -> id != null && id > 0).collect(Collectors.toSet());
                Set<Long> bedIds = relations.stream().map(NursePatientRelation::getBedId).filter(Objects::nonNull).collect(Collectors.toSet());

                if (patientIds.isEmpty() && bedIds.isEmpty()) {
                    return new ArrayList<>();
                }

                LambdaQueryWrapper<Patient> wrapper = new LambdaQueryWrapper<>();
                wrapper.eq(Patient::getStatus, 1);
                if (wardId != null) {
                    wrapper.eq(Patient::getWardId, wardId);
                }
                wrapper.and(w -> {
                    if (!patientIds.isEmpty() && !bedIds.isEmpty()) {
                        w.in(Patient::getId, patientIds).or().in(Patient::getBedId, bedIds);
                    } else if (!patientIds.isEmpty()) {
                        w.in(Patient::getId, patientIds);
                    } else {
                        w.in(Patient::getBedId, bedIds);
                    }
                });
                wrapper.orderByAsc(Patient::getBedNo);
                patients = list(wrapper);
            } else {
                // 默认不做限制，可查看该病区或全院所有在院病患
                LambdaQueryWrapper<Patient> wrapper = new LambdaQueryWrapper<>();
                if (wardId != null) {
                    wrapper.eq(Patient::getWardId, wardId);
                }
                wrapper.eq(Patient::getStatus, 1)
                       .orderByAsc(Patient::getBedNo);
                patients = list(wrapper);
            }
        } else if ("PATIENT".equals(role)) {
            // 患者：只看自己
            Patient my = getMyBoundPatientEntity();
            if (my != null) {
                patients.add(my);
            }
        }

        if (patients.isEmpty()) {
            return new ArrayList<>();
        }

        // 批量查询今日出入量与分配护士
        LocalDate today = LocalDate.now();
        List<Long> patientIds = patients.stream().map(Patient::getId).collect(Collectors.toList());

        LambdaQueryWrapper<DailySummary> sWrapper = new LambdaQueryWrapper<>();
        sWrapper.in(DailySummary::getPatientId, patientIds)
                .eq(DailySummary::getRecordDate, today);
        Map<Long, DailySummary> summaryMap = dailySummaryMapper.selectList(sWrapper).stream()
                .collect(Collectors.toMap(DailySummary::getPatientId, s -> s));

        // 查询过去24小时（从当前时刻倒推24小时）动态流水统计
        Map<Long, Patient24hStat> stat24hMap = query24hStats(patientIds);

        // 漏记哨兵：批量取每位患者最近一次记录时间 + 今日记录笔数（一次查询，避免 N+1）
        RecordPulse pulse = queryRecordPulse(patientIds, today);

        // 查出所有关联的护士（责任护士只显示一个，显示最后交班在该病患床位打勾的人）
        List<Long> bedIds = patients.stream().map(Patient::getBedId).filter(Objects::nonNull).collect(Collectors.toList());
        LambdaQueryWrapper<NursePatientRelation> rWrapper = new LambdaQueryWrapper<>();
        rWrapper.and(w -> {
            w.in(NursePatientRelation::getPatientId, patientIds);
            if (!bedIds.isEmpty()) {
                w.or().in(NursePatientRelation::getBedId, bedIds);
            }
        }).orderByDesc(NursePatientRelation::getId);
        List<NursePatientRelation> relList = relationMapper.selectList(rWrapper);
        
        // 每个病人及床位对应的最后交班打勾的护士ID（按 id 倒序遍历，首次出现即为最新交班人）
        Map<Long, Long> patientDutyNurseIdMap = new HashMap<>();
        Map<Long, Long> bedDutyNurseIdMap = new HashMap<>();
        for (NursePatientRelation r : relList) {
            if (r.getNurseId() != null) {
                if (r.getPatientId() != null) {
                    patientDutyNurseIdMap.putIfAbsent(r.getPatientId(), r.getNurseId());
                }
                if (r.getBedId() != null) {
                    bedDutyNurseIdMap.putIfAbsent(r.getBedId(), r.getNurseId());
                }
            }
        }

        Map<Long, String> nurseNameMap = nurseMapper.selectList(null).stream()
                .collect(Collectors.toMap(Nurse::getId, Nurse::getRealName, (k1, k2) -> k1));

        Map<Long, String> wardNameMap = wardMapper.selectList(null).stream()
                .collect(Collectors.toMap(Ward::getId, Ward::getWardName, (k1, k2) -> k1));

        // 判断当前登录人员是否为护士长/管理员，或获取当前护士的nurseId
        boolean isSuperOrHead = "HEAD_NURSE".equals(role) || "SUPER_ADMIN".equals(role) || "HOSPITAL_ADMIN".equals(role);
        Long currentNurseId = null;
        if ("NURSE".equals(role)) {
            SysUser currentUser = userMapper.selectById(userId);
            if (currentUser != null) {
                currentNurseId = currentUser.getBindRefId();
            }
        }

        List<PatientVO> voList = new ArrayList<>();
        for (Patient p : patients) {
            String wName = wardNameMap.getOrDefault(p.getWardId(), "");
            DailySummary s = summaryMap.get(p.getId());
            
            // 责任护士：优先取病人关联，若无则取床位关联，只取最后交班打勾的一位
            Long dutyNurseId = patientDutyNurseIdMap.get(p.getId());
            if (dutyNurseId == null && p.getBedId() != null) {
                dutyNurseId = bedDutyNurseIdMap.get(p.getBedId());
            }

            String nName = dutyNurseId != null ? nurseNameMap.get(dutyNurseId) : null;
            List<String> assignedNames = nName != null ? Collections.singletonList(nName) : Collections.emptyList();

            // 是否属于当前护士当班管辖：由最后交班打勾的护士管辖负责
            boolean isMyDuty = isSuperOrHead || (currentNurseId != null && Objects.equals(currentNurseId, dutyNurseId));

            Patient24hStat stat24h = stat24hMap.get(p.getId());
            PatientVO vo = convertToVO(p, wName, s, stat24h, nName, assignedNames, isMyDuty);
            applyRecordPulse(vo, p, pulse);
            voList.add(vo);
        }

        voList.sort(Comparator
                .comparing(PatientVO::getBedNo, BedNoComparator.INSTANCE)
                .thenComparing(PatientVO::getId, Comparator.nullsLast(Comparator.naturalOrder())));

        return voList;
    }

    @Override
    public PatientVO getPatientDetail(Long patientId) {
        Patient patient = getById(patientId);
        if (patient == null) {
            // 已办理出院的患者已从在院表移除，从出区归档表兜底查询以支持「今/全出区」只读查阅历史信息
            PatientDischargeLog discharged = dischargeLogMapper.selectOne(
                    new LambdaQueryWrapper<PatientDischargeLog>()
                            .eq(PatientDischargeLog::getPatientId, patientId)
                            .orderByDesc(PatientDischargeLog::getId)
                            .last("LIMIT 1"));
            if (discharged == null) {
                throw new BusinessException("病人档案不存在");
            }
            PatientVO archivedVO = new PatientVO();
            archivedVO.setId(discharged.getPatientId());
            archivedVO.setWardId(discharged.getWardId());
            archivedVO.setWardName(discharged.getWardName());
            archivedVO.setBedNo(discharged.getBedNo());
            archivedVO.setPatientName(discharged.getPatientName());
            archivedVO.setHospitalNo(discharged.getHospitalNo());
            archivedVO.setGender(discharged.getGender());
            archivedVO.setAge(discharged.getAge());
            archivedVO.setDiagnosis(discharged.getDiagnosis());
            archivedVO.setAdmissionType(discharged.getAdmissionType());
            archivedVO.setSourceWardName(discharged.getSourceWardName());
            archivedVO.setAssignedNurseId(discharged.getDutyNurseId());
            archivedVO.setAssignedNurseName(discharged.getDutyNurseName());
            archivedVO.setStatus(2);
            archivedVO.setIsMyDuty(false);
            archivedVO.setIsBound(false);
            return archivedVO;
        }
        checkPermission(patient);

        Ward ward = wardMapper.selectById(patient.getWardId());
        String wardName = ward != null ? ward.getWardName() : "";

        LambdaQueryWrapper<DailySummary> summaryWrapper = new LambdaQueryWrapper<>();
        summaryWrapper.eq(DailySummary::getPatientId, patientId)
                      .eq(DailySummary::getRecordDate, LocalDate.now());
        DailySummary summary = dailySummaryMapper.selectOne(summaryWrapper);

        // 查负责护士：责任护士只显示一个，显示最后交班（在该病患床位打勾）的人
        LambdaQueryWrapper<NursePatientRelation> relWrapper = new LambdaQueryWrapper<>();
        relWrapper.and(w -> {
            w.eq(NursePatientRelation::getPatientId, patientId);
            if (patient.getBedId() != null) {
                w.or().eq(NursePatientRelation::getBedId, patient.getBedId());
            }
        }).orderByDesc(NursePatientRelation::getId);
        List<NursePatientRelation> rels = relationMapper.selectList(relWrapper);
        Long dutyNurseId = rels.isEmpty() ? null : rels.get(0).getNurseId();

        Map<Long, String> nurseNameMap = nurseMapper.selectList(null).stream()
                .collect(Collectors.toMap(Nurse::getId, Nurse::getRealName, (k1, k2) -> k1));

        String nurseName = dutyNurseId != null ? nurseNameMap.get(dutyNurseId) : null;
        List<String> assignedNames = nurseName != null ? Collections.singletonList(nurseName) : Collections.emptyList();

        String role = UserContext.getRole();
        Long userId = UserContext.getUserId();
        boolean isSuperOrHead = "HEAD_NURSE".equals(role) || "SUPER_ADMIN".equals(role) || "HOSPITAL_ADMIN".equals(role);
        Long currentNurseId = null;
        if ("NURSE".equals(role)) {
            SysUser currentUser = userMapper.selectById(userId);
            if (currentUser != null) {
                currentNurseId = currentUser.getBindRefId();
            }
        }
        boolean isMyDuty = isSuperOrHead || (currentNurseId != null && Objects.equals(currentNurseId, dutyNurseId));

        Map<Long, Patient24hStat> stat24hMap = query24hStats(Collections.singletonList(patientId));
        Patient24hStat stat24h = stat24hMap.get(patientId);

        PatientVO detailVO = convertToVO(patient, wardName, summary, stat24h, nurseName, assignedNames, isMyDuty);
        applyRecordPulse(detailVO, patient, queryRecordPulse(Collections.singletonList(patientId), LocalDate.now()));
        return detailVO;
    }

    @Override
    public PatientVO getMyBoundPatient() {
        Patient p = getMyBoundPatientEntity();
        if (p == null) return null;
        return getPatientDetail(p.getId());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void dischargePatient(Long patientId) {
        Patient patient = getById(patientId);
        if (patient == null) {
            throw new BusinessException("病人不存在");
        }
        String currentRole = UserContext.getRole();
        boolean isAdminOrHead = "HEAD_NURSE".equals(currentRole)
                || "SUPER_ADMIN".equals(currentRole)
                || "HOSPITAL_ADMIN".equals(currentRole);

        // 查询当前最新责任护士
        LambdaQueryWrapper<NursePatientRelation> latestRelQuery = new LambdaQueryWrapper<>();
        latestRelQuery.and(w -> {
            w.eq(NursePatientRelation::getPatientId, patientId);
            if (patient.getBedId() != null) {
                w.or().eq(NursePatientRelation::getBedId, patient.getBedId());
            }
        }).orderByDesc(NursePatientRelation::getId).last("LIMIT 1");
        NursePatientRelation latestRel = relationMapper.selectOne(latestRelQuery);
        Long dutyNurseId = latestRel != null ? latestRel.getNurseId() : null;

        if (!isAdminOrHead) {
            if (!"NURSE".equals(currentRole)) {
                throw new BusinessException(403, "无办理出院权限");
            }
            Long currentUserId = UserContext.getUserId();
            SysUser currentUser = currentUserId != null ? userMapper.selectById(currentUserId) : null;
            Long myNurseId = currentUser != null ? currentUser.getBindRefId() : null;
            if (myNurseId == null || !Objects.equals(myNurseId, dutyNurseId)) {
                throw new BusinessException(403, "您不是该床位的当班责任护士，无权办理出院");
            }
        }

        // 0. 写入出区归档快照，支撑「今出区」「全出区」查询
        Ward ward = patient.getWardId() != null ? wardMapper.selectById(patient.getWardId()) : null;
        Nurse dutyNurse = dutyNurseId != null ? nurseMapper.selectById(dutyNurseId) : null;
        String operatorName = currentRole;
        Long currentUserId = UserContext.getUserId();
        if (currentUserId != null) {
            SysUser u = userMapper.selectById(currentUserId);
            if (u != null) {
                if (u.getBindRefId() != null) {
                    Nurse opNurse = nurseMapper.selectById(u.getBindRefId());
                    if (opNurse != null && opNurse.getRealName() != null) {
                        operatorName = opNurse.getRealName();
                    }
                } else if (u.getNickname() != null) {
                    operatorName = u.getNickname();
                }
            }
        }
        PatientDischargeLog logEntry = new PatientDischargeLog();
        logEntry.setHospitalId(patient.getHospitalId());
        logEntry.setPatientId(patient.getId());
        logEntry.setPatientName(patient.getPatientName());
        logEntry.setHospitalNo(patient.getHospitalNo());
        logEntry.setGender(patient.getGender());
        logEntry.setAge(patient.getAge());
        logEntry.setWardId(patient.getWardId());
        logEntry.setWardName(ward != null ? ward.getWardName() : "");
        logEntry.setBedNo(patient.getBedNo());
        logEntry.setDiagnosis(patient.getDiagnosis());
        logEntry.setAdmissionType(patient.getAdmissionType());
        logEntry.setSourceWardName(patient.getSourceWardName());
        logEntry.setDischargeType("DISCHARGED");
        logEntry.setDutyNurseId(dutyNurseId);
        logEntry.setDutyNurseName(dutyNurse != null ? dutyNurse.getRealName() : null);
        logEntry.setOperatorName(operatorName);
        logEntry.setDischargeTime(LocalDateTime.now());
        dischargeLogMapper.insert(logEntry);

        // 1. 释放原床位恢复为空闲状态
        if (patient.getBedId() != null) {
            Bed bed = bedMapper.selectById(patient.getBedId());
            if (bed != null) {
                bed.setStatus(0); // 恢复空床
                bedMapper.updateById(bed);
            }
        }

        // 2. 清理护士分配关联
        LambdaQueryWrapper<NursePatientRelation> relWrapper = new LambdaQueryWrapper<>();
        relWrapper.eq(NursePatientRelation::getPatientId, patientId);
        relationMapper.delete(relWrapper);

        // 3. 解除绑定的微信小程序用户
        if (patient.getBoundUserId() != null) {
            SysUser user = userMapper.selectById(patient.getBoundUserId());
            if (user != null) {
                user.setRole("NONE");
                user.setBindStatus(0);
                user.setBindRefId(null);
                userMapper.updateById(user);
            }
        }

        // 4. 清理每日出入量汇总记录
        LambdaQueryWrapper<DailySummary> summaryWrapper = new LambdaQueryWrapper<>();
        summaryWrapper.eq(DailySummary::getPatientId, patientId);
        dailySummaryMapper.delete(summaryWrapper);

        // 5. 按照用户明确需求：出院的数据直接物理删除！
        baseMapper.deletePhysicallyById(patientId);
    }

    @Override
    public List<DischargedPatientVO> listDischargedPatients(Long wardId, String range) {
        if (wardId == null) {
            return Collections.emptyList();
        }
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime startTime;
        LocalDateTime endTime;
        if ("month".equalsIgnoreCase(range)) {
            // 全出区：近一个月（30天）内出院/转出
            startTime = now.minusDays(30);
            endTime = now;
        } else {
            // 今出区：当天 00:00:00 ~ 23:59:59（当天24点前）
            LocalDate today = LocalDate.now();
            startTime = today.atStartOfDay();
            endTime = today.atTime(23, 59, 59);
        }

        LambdaQueryWrapper<PatientDischargeLog> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(PatientDischargeLog::getWardId, wardId)
                .ge(PatientDischargeLog::getDischargeTime, startTime)
                .le(PatientDischargeLog::getDischargeTime, endTime)
                .orderByDesc(PatientDischargeLog::getDischargeTime)
                .orderByDesc(PatientDischargeLog::getId);

        List<PatientDischargeLog> logs = dischargeLogMapper.selectList(wrapper);
        List<DischargedPatientVO> result = new ArrayList<>();
        for (PatientDischargeLog item : logs) {
            DischargedPatientVO vo = new DischargedPatientVO();
            BeanUtils.copyProperties(item, vo);
            vo.setLocked(true);
            if ("TRANSFERRED_OUT".equals(item.getDischargeType())) {
                String toWard = item.getToWardName() != null ? item.getToWardName() : "";
                String toBed = item.getToBedNo() != null ? item.getToBedNo() : "";
                vo.setStatusText("已转科至 " + toWard + (toBed.isEmpty() ? "" : (" " + toBed)));
            } else {
                vo.setStatusText("已出院");
            }
            result.add(vo);
        }
        return result;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void unbindPatientWechat(Long patientId) {
        Patient patient = getById(patientId);
        if (patient == null) {
            throw new BusinessException("病患档案不存在");
        }
        Long boundUserId = patient.getBoundUserId();
        if (boundUserId != null) {
            userMapper.update(null, new LambdaUpdateWrapper<SysUser>()
                    .eq(SysUser::getId, boundUserId)
                    .set(SysUser::getRole, "NONE")
                    .set(SysUser::getBindStatus, 0)
                    .set(SysUser::getBindRefId, null));
            update(null, new LambdaUpdateWrapper<Patient>()
                    .eq(Patient::getId, patientId)
                    .set(Patient::getBoundUserId, null));
        }
    }

    @Override
    public byte[] buildImportTemplate(Long wardId) {
        // 决定示例行中预填的病区名称与空床号，方便用户对照填写
        Ward sampleWard = null;
        if (wardId != null && ScopeContext.canAccessWard(wardId)) {
            sampleWard = wardMapper.selectById(wardId);
        }
        if (sampleWard == null) {
            List<Ward> wards = wardMapper.selectList(new LambdaQueryWrapper<Ward>()
                    .orderByAsc(Ward::getSortOrder)
                    .orderByAsc(Ward::getId));
            for (Ward w : wards) {
                if (ScopeContext.canAccessWard(w.getId())) {
                    sampleWard = w;
                    break;
                }
            }
        }

        String sampleWardName = sampleWard != null ? sampleWard.getWardName() : "示例病区(请填系统内病区全称)";
        String sampleBedNo = "01床";
        if (sampleWard != null) {
            List<Bed> emptyBeds = bedMapper.selectList(new LambdaQueryWrapper<Bed>()
                    .eq(Bed::getWardId, sampleWard.getId())
                    .eq(Bed::getStatus, 0)
                    .orderByAsc(Bed::getSortOrder)
                    .orderByAsc(Bed::getBedNo));
            if (!emptyBeds.isEmpty()) {
                sampleBedNo = emptyBeds.get(0).getBedNo();
            }
        }

        SimpleExcelExporter exporter = new SimpleExcelExporter("病患批量导入模板");

        // 第 1 行：标准表头（带 * 号为必填项）
        exporter.addRow(Arrays.asList(
                "住院号*",
                "病患姓名*",
                "所属病区*",
                "床位号*",
                "性别",
                "年龄",
                "群体类别",
                "入院方式",
                "护理级别",
                "测出入量医嘱",
                "留置管路",
                "入院日期*",
                "临床诊断"
        ), SimpleExcelExporter.STYLE_HEADER);

        // 第 2 行：填写说明（导入时自动跳过）
        exporter.addRow(Arrays.asList(
                "必填，不可重复，如 ZY202611003",
                "必填，如 张三",
                "必填，填病区全称（若弹窗选了默认病区可留空）",
                "必填，填该病区空床位号，如 " + sampleBedNo,
                "男 / 女（默认男）",
                "0~120 整数（默认50）",
                "成人 / 婴儿（默认成人）",
                "平诊 / 急诊（默认平诊）",
                "特级护理 / 一级护理 / 二级护理 / 三级护理（默认二级护理）",
                "开启监测 / 不测（默认开启监测）",
                "选填，多个用顿号或逗号分隔（如：留置导尿管、胃肠减压管、引流管(胸/腹腔)、PICC置管、中心静脉导管、输液港、鼻胆管、腹腔引流管、其他管道，亦支持常见简称或自定义管路名）",
                "格式 YYYY-MM-DD（留空默认今日）",
                "选填，临床主要诊断"
        ), SimpleExcelExporter.STYLE_MUTED);

        // 第 3 行：示例数据（住院号带「示例」字样，导入时自动跳过）
        exporter.addRow(Arrays.asList(
                "ZY202611001(示例)",
                "张三(示例)",
                sampleWardName,
                sampleBedNo,
                "男",
                "56",
                "成人",
                "平诊",
                "二级护理",
                "开启监测",
                "留置导尿管、PICC置管",
                LocalDate.now().toString(),
                "胆囊结石伴急性胆囊炎"
        ), SimpleExcelExporter.STYLE_DATA);

        try {
            return exporter.exportToBytes();
        } catch (IOException e) {
            throw new BusinessException("生成导入模板失败：" + e.getMessage());
        }
    }

    @Override
    public PatientImportResultVO importPatients(MultipartFile file, Long defaultWardId) {
        String currentRole = UserContext.getRole();
        if (!"NURSE".equals(currentRole) && !"HEAD_NURSE".equals(currentRole)
                && !"SUPER_ADMIN".equals(currentRole) && !"HOSPITAL_ADMIN".equals(currentRole)) {
            throw new BusinessException(403, "无批量导入病患档案权限");
        }
        if (file == null || file.isEmpty()) {
            throw new BusinessException("请先选择需要上传的 Excel 或 CSV 文件");
        }
        if (file.getSize() > 5L * 1024 * 1024) {
            throw new BusinessException("上传文件不能超过 5MB");
        }

        List<SimpleExcelReader.SheetRow> rows;
        try {
            rows = SimpleExcelReader.read(file.getInputStream(), file.getOriginalFilename());
        } catch (IllegalArgumentException e) {
            throw new BusinessException(e.getMessage());
        } catch (IOException e) {
            throw new BusinessException("读取导入文件失败：" + e.getMessage());
        }

        if (rows.isEmpty()) {
            throw new BusinessException("导入文件为空，请使用模板填写病患信息后上传");
        }

        // 查找表头行（默认第一行，兼容前面有空行）
        int headerIdx = -1;
        Map<String, Integer> colMap = new HashMap<>();
        for (int i = 0; i < Math.min(rows.size(), 5); i++) {
            Map<String, Integer> candidate = parseImportHeader(rows.get(i));
            if (candidate.containsKey("hospitalNo") || candidate.containsKey("patientName")) {
                headerIdx = i;
                colMap = candidate;
                break;
            }
        }
        if (headerIdx < 0) {
            throw new BusinessException("未识别到有效的表头列，请下载最新的病患导入模板并按模板格式填写");
        }
        if (!colMap.containsKey("hospitalNo") || !colMap.containsKey("patientName") || !colMap.containsKey("bedNo")) {
            throw new BusinessException("模板缺少必要列（住院号、病患姓名、床位号），请重新下载标准导入模板");
        }
        if (!colMap.containsKey("wardName") && defaultWardId == null) {
            throw new BusinessException("模板缺少「所属病区」列，请在模板中保留该列或在弹窗中选择默认病区");
        }

        // 预加载病区、床位、已有住院号与字典
        List<Ward> allWards = wardMapper.selectList(null);
        Map<Long, Ward> wardById = new HashMap<>();
        Map<String, Ward> wardByName = new HashMap<>();
        for (Ward w : allWards) {
            wardById.put(w.getId(), w);
            if (w.getWardName() != null) {
                wardByName.put(w.getWardName().trim().toLowerCase(Locale.ROOT), w);
            }
        }

        Ward defaultWard = null;
        if (defaultWardId != null) {
            defaultWard = wardById.get(defaultWardId);
            if (defaultWard == null) {
                throw new BusinessException("所选默认病区不存在");
            }
            if (!ScopeContext.canAccessWard(defaultWard.getId())) {
                throw new BusinessException(403, "无权向所选默认病区导入病患");
            }
        }

        List<Bed> allBeds = bedMapper.selectList(null);
        Map<Long, List<Bed>> bedsByWard = new HashMap<>();
        for (Bed b : allBeds) {
            bedsByWard.computeIfAbsent(b.getWardId(), k -> new ArrayList<>()).add(b);
        }

        Set<String> existingHospitalNos = list(new LambdaQueryWrapper<Patient>()
                .select(Patient::getHospitalNo))
                .stream()
                .map(Patient::getHospitalNo)
                .filter(Objects::nonNull)
                .map(s -> s.trim().toLowerCase(Locale.ROOT))
                .collect(Collectors.toSet());

        // 构建字典反查表（支持中文标签和编码双向匹配）
        Long hospitalId = TenantContext.getHospitalId();
        Map<String, List<DictItemVO>> dictBatch = dictService.batchItems(
                hospitalId,
                Arrays.asList("patient_type", "admission_type", "nursing_level", "drainage_tube")
        );
        Map<String, String> patientTypeLookup = buildDictLookup("patient_type", dictBatch);
        Map<String, String> admissionTypeLookup = buildDictLookup("admission_type", dictBatch);
        Map<String, String> nursingLevelLookup = buildDictLookup("nursing_level", dictBatch);
        Map<String, String> drainageTubeLookup = buildDictLookup("drainage_tube", dictBatch);

        Set<Long> occupiedBedIdsInBatch = new HashSet<>();
        PatientImportResultVO result = new PatientImportResultVO();

        for (int i = headerIdx + 1; i < rows.size(); i++) {
            SimpleExcelReader.SheetRow row = rows.get(i);
            if (row.isBlank()) {
                continue;
            }

            String hospitalNo = getColVal(row, colMap, "hospitalNo");
            String patientName = getColVal(row, colMap, "patientName");

            // 自动跳过模板自带的「填写说明」行与「示例」行
            if (isInstructionOrSampleRow(hospitalNo, patientName)) {
                result.setSkippedCount(result.getSkippedCount() + 1);
                continue;
            }

            result.setTotalCount(result.getTotalCount() + 1);
            List<String> rowErrors = new ArrayList<>();

            // 1. 住院号
            if (hospitalNo.isEmpty()) {
                rowErrors.add("住院号不能为空");
            } else if (existingHospitalNos.contains(hospitalNo.toLowerCase(Locale.ROOT))) {
                rowErrors.add("住院号【" + hospitalNo + "】已存在或文件内重复");
            }

            // 2. 病患姓名
            if (patientName.isEmpty()) {
                rowErrors.add("病患姓名不能为空");
            }

            // 3. 所属病区
            String wardNameText = getColVal(row, colMap, "wardName");
            Ward targetWard = null;
            if (!wardNameText.isEmpty()) {
                targetWard = wardByName.get(wardNameText.toLowerCase(Locale.ROOT));
                if (targetWard == null) {
                    rowErrors.add("所属病区【" + wardNameText + "】不存在");
                }
            } else if (defaultWard != null) {
                targetWard = defaultWard;
            } else {
                rowErrors.add("所属病区不能为空");
            }
            if (targetWard != null && !ScopeContext.canAccessWard(targetWard.getId())) {
                rowErrors.add("无权向病区【" + targetWard.getWardName() + "】导入病患");
                targetWard = null;
            }

            // 4. 床位号
            String bedNoText = getColVal(row, colMap, "bedNo");
            Bed targetBed = null;
            if (bedNoText.isEmpty()) {
                rowErrors.add("床位号不能为空");
            } else if (targetWard != null) {
                targetBed = resolveBedInWard(bedsByWard.get(targetWard.getId()), bedNoText);
                if (targetBed == null) {
                    rowErrors.add("病区【" + targetWard.getWardName() + "】下未找到床位【" + bedNoText + "】");
                } else if ((targetBed.getStatus() != null && targetBed.getStatus() == 1)
                        || occupiedBedIdsInBatch.contains(targetBed.getId())) {
                    rowErrors.add("床位【" + targetBed.getBedNo() + "】已被占用或与同批次其他行冲突");
                    targetBed = null;
                }
            }

            // 5. 性别（默认男=1）
            String genderText = getColVal(row, colMap, "gender");
            Integer gender = parseGender(genderText);
            if (gender == null) {
                rowErrors.add("性别【" + genderText + "】格式无效，请填「男」或「女」");
            }

            // 6. 年龄（默认50）
            String ageText = getColVal(row, colMap, "age");
            Integer age = parseAge(ageText);
            if (age == null) {
                rowErrors.add("年龄【" + ageText + "】格式无效，请填 0~120 的整数");
            }

            // 7. 群体类别（默认 ADULT）
            String patientTypeText = getColVal(row, colMap, "patientType");
            String patientType = resolveDictValue(patientTypeText, patientTypeLookup, "ADULT");
            if (patientType == null) {
                rowErrors.add("群体类别【" + patientTypeText + "】无效");
            }

            // 8. 入院方式（默认 ROUTINE）
            String admissionTypeText = getColVal(row, colMap, "admissionType");
            String admissionType = resolveDictValue(admissionTypeText, admissionTypeLookup, "ROUTINE");
            if (admissionType == null) {
                rowErrors.add("入院方式【" + admissionTypeText + "】无效");
            }

            // 9. 护理级别（默认 LEVEL_2）
            String nursingLevelText = getColVal(row, colMap, "nursingLevel");
            String nursingLevel = resolveDictValue(nursingLevelText, nursingLevelLookup, "LEVEL_2");
            if (nursingLevel == null) {
                rowErrors.add("护理级别【" + nursingLevelText + "】无效");
            }

            // 10. 测出入量医嘱（默认 1）
            String needIoText = getColVal(row, colMap, "needIoRecord");
            Integer needIoRecord = parseNeedIoRecord(needIoText);
            if (needIoRecord == null) {
                rowErrors.add("测出入量医嘱【" + needIoText + "】无效，请填「开启监测」或「不测」");
            }

            // 11. 留置管路（选填，支持多选分隔；优先匹配字典与常见临床简称，未收录的自定义管路原样保留不阻断导入）
            String tubesText = getColVal(row, colMap, "drainageTubes");
            String drainageTubes = "";
            if (!tubesText.isEmpty() && !"无".equals(tubesText) && !"-".equals(tubesText)) {
                String[] parts = tubesText.split("[、,，;；/]+");
                List<String> resolvedTubes = new ArrayList<>();
                for (String part : parts) {
                    String token = part.trim();
                    if (token.isEmpty() || "无".equals(token)) continue;
                    String code = resolveDrainageTube(token, drainageTubeLookup);
                    if (!resolvedTubes.contains(code)) {
                        resolvedTubes.add(code);
                    }
                }
                drainageTubes = String.join(",", resolvedTubes);
            }

            // 12. 入院日期（留空默认今日）
            String admissionDateText = getColVal(row, colMap, "admissionDate");
            LocalDate admissionDate = parseAdmissionDate(admissionDateText);
            if (admissionDate == null) {
                rowErrors.add("入院日期【" + admissionDateText + "】格式无效，请使用 YYYY-MM-DD");
            }

            // 13. 临床诊断（选填）
            String diagnosis = getColVal(row, colMap, "diagnosis");

            if (!rowErrors.isEmpty()) {
                result.addError(row.getRowNum(), hospitalNo, patientName, String.join("；", rowErrors));
                continue;
            }

            try {
                Patient patient = new Patient();
                patient.setHospitalId(targetWard.getHospitalId() != null ? targetWard.getHospitalId() : hospitalId);
                patient.setWardId(targetWard.getId());
                patient.setBedId(targetBed.getId());
                patient.setBedNo(targetBed.getBedNo());
                patient.setHospitalNo(hospitalNo);
                patient.setPatientName(patientName);
                patient.setGender(gender);
                patient.setAge(age);
                patient.setWeight(65.0);
                patient.setPatientType(patientType);
                patient.setAdmissionType(admissionType);
                patient.setNursingLevel(nursingLevel);
                patient.setNeedIoRecord(needIoRecord);
                patient.setDrainageTubes(drainageTubes);
                patient.setAdmissionDate(admissionDate);
                patient.setDiagnosis(diagnosis);
                patient.setStatus(1);
                save(patient);

                targetBed.setStatus(1);
                bedMapper.updateById(targetBed);

                existingHospitalNos.add(hospitalNo.toLowerCase(Locale.ROOT));
                occupiedBedIdsInBatch.add(targetBed.getId());
                result.setSuccessCount(result.getSuccessCount() + 1);
            } catch (Exception e) {
                result.addError(row.getRowNum(), hospitalNo, patientName, "写入数据库失败：" + e.getMessage());
            }
        }

        return result;
    }

    private Map<String, Integer> parseImportHeader(SimpleExcelReader.SheetRow row) {
        Map<String, Integer> map = new HashMap<>();
        List<String> cells = row.getCells();
        for (int i = 0; i < cells.size(); i++) {
            String raw = cells.get(i);
            if (raw == null) continue;
            String key = raw.replace("*", "")
                    .replace("＊", "")
                    .replaceAll("\\s+", "")
                    .replaceAll("[（(].*?[）)]", "")
                    .trim();
            if (key.isEmpty()) continue;

            if (key.equals("住院号") || key.equals("病案号")) {
                map.putIfAbsent("hospitalNo", i);
            } else if (key.equals("病患姓名") || key.equals("患者姓名") || key.equals("姓名")) {
                map.putIfAbsent("patientName", i);
            } else if (key.equals("所属病区") || key.equals("病区") || key.equals("所属病房") || key.equals("病房")) {
                map.putIfAbsent("wardName", i);
            } else if (key.equals("床位号") || key.equals("所在床位") || key.equals("床位")) {
                map.putIfAbsent("bedNo", i);
            } else if (key.equals("性别")) {
                map.putIfAbsent("gender", i);
            } else if (key.equals("年龄")) {
                map.putIfAbsent("age", i);
            } else if (key.equals("群体类别") || key.equals("人群类别") || key.equals("患者类别")) {
                map.putIfAbsent("patientType", i);
            } else if (key.equals("入院方式") || key.equals("入院途径")) {
                map.putIfAbsent("admissionType", i);
            } else if (key.equals("护理级别") || key.equals("护理等级")) {
                map.putIfAbsent("nursingLevel", i);
            } else if (key.equals("测出入量医嘱") || key.equals("测出入量") || key.equals("出入量监测")) {
                map.putIfAbsent("needIoRecord", i);
            } else if (key.equals("留置管路") || key.equals("留置管道")) {
                map.putIfAbsent("drainageTubes", i);
            } else if (key.equals("入院日期") || key.equals("入院时间")) {
                map.putIfAbsent("admissionDate", i);
            } else if (key.equals("临床诊断") || key.equals("临床主要诊断") || key.equals("主要诊断") || key.equals("诊断")) {
                map.putIfAbsent("diagnosis", i);
            }
        }
        return map;
    }

    private String getColVal(SimpleExcelReader.SheetRow row, Map<String, Integer> colMap, String key) {
        Integer idx = colMap.get(key);
        return idx == null ? "" : row.getCell(idx);
    }

    private boolean isInstructionOrSampleRow(String hospitalNo, String patientName) {
        if (hospitalNo.startsWith("必填") || hospitalNo.startsWith("填写说明")) {
            return true;
        }
        return hospitalNo.contains("(示例)") || hospitalNo.contains("（示例）")
                || patientName.contains("(示例)") || patientName.contains("（示例）");
    }

    private Bed resolveBedInWard(List<Bed> beds, String bedNoText) {
        if (beds == null || beds.isEmpty() || bedNoText == null || bedNoText.trim().isEmpty()) {
            return null;
        }
        String normalized = bedNoText.trim().replaceAll("\\s+", "").toLowerCase(Locale.ROOT);
        // 1. 精确匹配 bedNo
        for (Bed b : beds) {
            if (b.getBedNo() != null
                    && b.getBedNo().trim().replaceAll("\\s+", "").toLowerCase(Locale.ROOT).equals(normalized)) {
                return b;
            }
        }
        // 2. 匹配 roomNo-bedNo（兼容下拉框展示格式 "01号房间 - 01床"）
        for (Bed b : beds) {
            if (b.getRoomNo() != null && !b.getRoomNo().trim().isEmpty() && b.getBedNo() != null) {
                String combined = (b.getRoomNo().trim() + "-" + b.getBedNo().trim())
                        .replaceAll("\\s+", "").toLowerCase(Locale.ROOT);
                if (combined.equals(normalized)) {
                    return b;
                }
            }
        }
        // 3. 兼容省略「床」字（如输入 "01" 匹配 "01床"），仅在唯一匹配时生效
        String stripped = normalized.endsWith("床") ? normalized.substring(0, normalized.length() - 1) : normalized;
        List<Bed> fuzzyMatches = new ArrayList<>();
        for (Bed b : beds) {
            if (b.getBedNo() == null) continue;
            String bn = b.getBedNo().trim().replaceAll("\\s+", "").toLowerCase(Locale.ROOT);
            String bnStripped = bn.endsWith("床") ? bn.substring(0, bn.length() - 1) : bn;
            if (bnStripped.equals(stripped)) {
                fuzzyMatches.add(b);
            }
        }
        return fuzzyMatches.size() == 1 ? fuzzyMatches.get(0) : null;
    }

    private Map<String, String> buildDictLookup(String dictCode, Map<String, List<DictItemVO>> dictBatch) {
        Map<String, String> lookup = new HashMap<>();
        // 先放内置字典作为兜底
        DictDefaults.TypeDef def = DictDefaults.map().get(dictCode);
        if (def != null) {
            for (DictDefaults.Item item : def.items) {
                lookup.put(item.value.trim().toLowerCase(Locale.ROOT), item.value);
                lookup.put(item.label.trim().toLowerCase(Locale.ROOT), item.value);
            }
        }
        // 再用数据库中的启用字典覆盖/补充
        List<DictItemVO> items = dictBatch != null ? dictBatch.get(dictCode) : null;
        if (items != null) {
            for (DictItemVO item : items) {
                if (item.getValue() != null) {
                    lookup.put(item.getValue().trim().toLowerCase(Locale.ROOT), item.getValue());
                    if (item.getLabel() != null) {
                        lookup.put(item.getLabel().trim().toLowerCase(Locale.ROOT), item.getValue());
                    }
                }
            }
        }
        return lookup;
    }

    private String resolveDictValue(String text, Map<String, String> lookup, String defaultValue) {
        if (text == null || text.trim().isEmpty()) {
            return defaultValue;
        }
        return lookup.get(text.trim().toLowerCase(Locale.ROOT));
    }

    /**
     * 解析留置管路：优先命中系统字典，其次匹配临床常用简称/别名，
     * 其余未收录的自定义管路（如鼻肠管、T管引流）原样保留，前端列表可直接展示中文名称。
     */
    private String resolveDrainageTube(String token, Map<String, String> drainageTubeLookup) {
        String lower = token.trim().toLowerCase(Locale.ROOT);
        String exact = drainageTubeLookup.get(lower);
        if (exact != null) {
            return exact;
        }
        // 常见临床别名归类
        if ("导尿管".equals(lower) || "尿管".equals(lower) || "留置尿管".equals(lower) || "导尿".equals(lower)) {
            return "CATHER";
        }
        if ("胃管".equals(lower) || "鼻胃管".equals(lower) || "胃肠减压".equals(lower)) {
            return "GASTRIC";
        }
        if ("深静脉置管".equals(lower) || "深静脉导管".equals(lower) || "中心静脉置管".equals(lower)
                || "深静脉".equals(lower) || "颈内静脉置管".equals(lower) || "锁骨下静脉置管".equals(lower)) {
            return "CVC";
        }
        if ("picc管".equals(lower) || "经外周中心静脉导管".equals(lower)) {
            return "PICC";
        }
        if ("引流管".equals(lower) || "胸腔引流管".equals(lower) || "胸管".equals(lower) || "胸腔闭式引流管".equals(lower)) {
            return "DRAINAGE";
        }
        if ("腹腔引流".equals(lower) || "腹腔管".equals(lower)) {
            return "ABDOM_DRAIN";
        }
        // 未收录的临床自定义管路（如 鼻肠管、T管引流、PTCD 等）直接保留原名，避免阻断导入
        return token.trim();
    }

    private Integer parseGender(String text) {
        if (text == null || text.trim().isEmpty()) {
            return 1;
        }
        String t = text.trim().toLowerCase(Locale.ROOT);
        if ("男".equals(t) || "1".equals(t) || "m".equals(t) || "male".equals(t)) {
            return 1;
        }
        if ("女".equals(t) || "2".equals(t) || "f".equals(t) || "female".equals(t)) {
            return 2;
        }
        return null;
    }

    private Integer parseAge(String text) {
        if (text == null || text.trim().isEmpty()) {
            return 50;
        }
        String cleaned = text.trim().replace("岁", "").trim();
        try {
            int val = Integer.parseInt(cleaned);
            return (val >= 0 && val <= 120) ? val : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private Integer parseNeedIoRecord(String text) {
        if (text == null || text.trim().isEmpty()) {
            return 1;
        }
        String t = text.trim().toLowerCase(Locale.ROOT);
        if ("开启监测".equals(t) || "监测中".equals(t) || "监测".equals(t) || "开启".equals(t)
                || "是".equals(t) || "1".equals(t) || "true".equals(t)) {
            return 1;
        }
        if ("不测".equals(t) || "关闭".equals(t) || "否".equals(t) || "0".equals(t) || "false".equals(t)) {
            return 0;
        }
        return null;
    }

    private LocalDate parseAdmissionDate(String text) {
        if (text == null || text.trim().isEmpty()) {
            return LocalDate.now();
        }
        String t = text.trim();
        // 兼容带时分秒的日期字符串，截取前段日期
        if (t.contains(" ")) {
            t = t.split("\\s+")[0];
        }
        if (t.contains("T")) {
            t = t.split("T")[0];
        }
        // 兼容中文日期 2026年11月30日
        t = t.replace("年", "-").replace("月", "-").replace("日", "");

        String[] patterns = {"yyyy-MM-dd", "yyyy-M-d", "yyyy/MM/dd", "yyyy/M/d", "yyyy.MM.dd", "yyyy.M.d", "yyyyMMdd"};
        for (String p : patterns) {
            try {
                return LocalDate.parse(t, DateTimeFormatter.ofPattern(p));
            } catch (DateTimeParseException ignored) {
            }
        }
        // 兜底尝试 Excel 日期序列号
        String fromSerial = SimpleExcelReader.tryExcelSerialToDate(t);
        if (fromSerial != null) {
            try {
                return LocalDate.parse(fromSerial);
            } catch (DateTimeParseException ignored) {
            }
        }
        return null;
    }

    private Patient getMyBoundPatientEntity() {
        Long userId = UserContext.getUserId();
        if (userId == null) return null;

        LambdaQueryWrapper<Patient> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(Patient::getBoundUserId, userId)
               .eq(Patient::getStatus, 1)
               .last("limit 1");
        return getOne(wrapper);
    }

    private void checkPermission(Patient patient) {
        String role = UserContext.getRole();
        Long userId = UserContext.getUserId();

        if ("HEAD_NURSE".equals(role) || "SUPER_ADMIN".equals(role) || "HOSPITAL_ADMIN".equals(role)) {
            return; // 护士长和管理员拥有全部查看权限
        }
        if ("NURSE".equals(role)) {
            SysUser user = userMapper.selectById(userId);
            if (user == null || user.getBindRefId() == null) {
                throw new BusinessException(403, "未绑定护士工号");
            }
            // 护士可全量查阅病区病患档案及出入量流水（满足换班后仍可查询的需求）
            return;
        }
        if ("PATIENT".equals(role)) {
            if (!userId.equals(patient.getBoundUserId())) {
                throw new BusinessException(403, "只能查看本人的出入量数据");
            }
        }
    }

    private static class Patient24hStat {
        BigDecimal urine = BigDecimal.ZERO;
        BigDecimal iv = BigDecimal.ZERO;
        BigDecimal totalIn = BigDecimal.ZERO;
        BigDecimal totalOut = BigDecimal.ZERO;
        boolean hasRecords = false;
    }

    private Map<Long, Patient24hStat> query24hStats(List<Long> patientIds) {
        Map<Long, Patient24hStat> map = new HashMap<>();
        if (patientIds == null || patientIds.isEmpty()) {
            return map;
        }
        for (Long pid : patientIds) {
            map.put(pid, new Patient24hStat());
        }

        LocalDateTime now = LocalDateTime.now();
        LocalDateTime past24h = now.minusHours(24);

        LambdaQueryWrapper<OutputRecord> outQuery = new LambdaQueryWrapper<>();
        outQuery.in(OutputRecord::getPatientId, patientIds)
                .ge(OutputRecord::getRecordTime, past24h)
                .le(OutputRecord::getRecordTime, now);
        List<OutputRecord> outList = outputRecordMapper.selectList(outQuery);
        for (OutputRecord r : outList) {
            Patient24hStat stat = map.get(r.getPatientId());
            if (stat != null && r.getAmount() != null) {
                stat.hasRecords = true;
                stat.totalOut = stat.totalOut.add(r.getAmount());
                if ("URINE".equalsIgnoreCase(r.getOutputType())) {
                    stat.urine = stat.urine.add(r.getAmount());
                }
            }
        }

        LambdaQueryWrapper<IntakeRecord> inQuery = new LambdaQueryWrapper<>();
        inQuery.in(IntakeRecord::getPatientId, patientIds)
                .ge(IntakeRecord::getRecordTime, past24h)
                .le(IntakeRecord::getRecordTime, now);
        List<IntakeRecord> inList = intakeRecordMapper.selectList(inQuery);
        for (IntakeRecord r : inList) {
            Patient24hStat stat = map.get(r.getPatientId());
            if (stat != null && r.getAmount() != null) {
                stat.hasRecords = true;
                stat.totalIn = stat.totalIn.add(r.getAmount());
                if ("IV".equalsIgnoreCase(r.getIntakeType()) || (r.getItemName() != null && (r.getItemName().contains("输液") || r.getItemName().contains("静脉")))) {
                    stat.iv = stat.iv.add(r.getAmount());
                }
            }
        }

        return map;
    }

    /** 记录活跃度聚合结果（漏记哨兵） */
    private static class RecordPulse {
        Map<Long, LocalDateTime> lastTime = new HashMap<>();
        Map<Long, Integer> todayCount = new HashMap<>();

        void accept(Long patientId, LocalDateTime recordTime, LocalDate recordDate, LocalDate today) {
            if (patientId == null || recordTime == null) {
                return;
            }
            LocalDateTime current = lastTime.get(patientId);
            if (current == null || recordTime.isAfter(current)) {
                lastTime.put(patientId, recordTime);
            }
            if (today.equals(recordDate)) {
                todayCount.merge(patientId, 1, Integer::sum);
            }
        }
    }

    /**
     * 一次查出近 3 天记录时间，算出「最近一次记录」与「今日笔数」
     */
    private RecordPulse queryRecordPulse(List<Long> patientIds, LocalDate today) {
        RecordPulse pulse = new RecordPulse();
        if (patientIds == null || patientIds.isEmpty()) {
            return pulse;
        }
        LocalDate from = today.minusDays(2);

        LambdaQueryWrapper<IntakeRecord> iw = new LambdaQueryWrapper<>();
        iw.select(IntakeRecord::getPatientId, IntakeRecord::getRecordTime, IntakeRecord::getRecordDate)
                .in(IntakeRecord::getPatientId, patientIds)
                .ge(IntakeRecord::getRecordDate, from);
        for (IntakeRecord r : intakeRecordMapper.selectList(iw)) {
            pulse.accept(r.getPatientId(), r.getRecordTime(), r.getRecordDate(), today);
        }

        LambdaQueryWrapper<OutputRecord> ow = new LambdaQueryWrapper<>();
        ow.select(OutputRecord::getPatientId, OutputRecord::getRecordTime, OutputRecord::getRecordDate)
                .in(OutputRecord::getPatientId, patientIds)
                .ge(OutputRecord::getRecordDate, from);
        for (OutputRecord r : outputRecordMapper.selectList(ow)) {
            pulse.accept(r.getPatientId(), r.getRecordTime(), r.getRecordDate(), today);
        }
        return pulse;
    }

    /**
     * 把「距上次记录多久 / 是否需要补记」写入 VO
     */
    private void applyRecordPulse(PatientVO vo, Patient p, RecordPulse pulse) {
        LocalDateTime last = pulse.lastTime.get(p.getId());
        int todayCount = pulse.todayCount.getOrDefault(p.getId(), 0);
        vo.setTodayRecordCount(todayCount);
        vo.setLastRecordTime(last);

        boolean needIo = p.getNeedIoRecord() == null || p.getNeedIoRecord() == 1;
        if (!needIo) {
            vo.setIsMissed(false);
            vo.setHoursSinceLastRecord(null);
            return;
        }

        if (last == null) {
            vo.setHoursSinceLastRecord(null);
            // 非今日新入院的患者，至今没有任何记录 -> 需要补记
            boolean admittedBeforeToday = p.getAdmissionDate() != null && p.getAdmissionDate().isBefore(LocalDate.now());
            vo.setIsMissed(admittedBeforeToday);
            return;
        }

        long minutes = Duration.between(last, LocalDateTime.now()).toMinutes();
        double hours = Math.max(0, minutes / 60.0);
        vo.setHoursSinceLastRecord(Math.round(hours * 10) / 10.0);
        vo.setIsMissed(hours >= 4);
    }

    /**
     * 规范化一级护理专属标志位：仅一级护理（LEVEL_1）允许为 0/1，其余护理级别统一置 0。
     */
    private void normalizeLevel1Flags(Patient patient) {
        if ("LEVEL_1".equals(patient.getNursingLevel())) {
            patient.setEcgMonitoring(Integer.valueOf(1).equals(patient.getEcgMonitoring()) ? 1 : 0);
            int serious = Integer.valueOf(1).equals(patient.getSeriouslyIll()) ? 1 : 0;
            int critical = Integer.valueOf(1).equals(patient.getCriticallyIll()) ? 1 : 0;
            // 若同时传入病重和病危，以病危优先
            if (critical == 1) {
                serious = 0;
            }
            patient.setSeriouslyIll(serious);
            patient.setCriticallyIll(critical);
        } else {
            patient.setEcgMonitoring(0);
            patient.setSeriouslyIll(0);
            patient.setCriticallyIll(0);
        }
    }

    private PatientVO convertToVO(Patient p, String wardName, DailySummary summary, String assignedNurseName) {
        return convertToVO(p, wardName, summary, null, assignedNurseName, null, false);
    }

    private PatientVO convertToVO(Patient p, String wardName, DailySummary summary, Patient24hStat stat24h, String assignedNurseName, List<String> assignedNurseNames, Boolean isMyDuty) {
        PatientVO vo = new PatientVO();
        BeanUtils.copyProperties(p, vo);
        vo.setWardName(wardName);
        vo.setIsBound(p.getBoundUserId() != null);
        vo.setAssignedNurseName(assignedNurseName);
        vo.setAssignedNurseNames(assignedNurseNames);
        vo.setIsMyDuty(isMyDuty);

        if (summary != null) {
            vo.setTodayIntake(summary.getTotalIntake() != null ? summary.getTotalIntake() : BigDecimal.ZERO);
            vo.setTodayOutput(summary.getTotalOutput() != null ? summary.getTotalOutput() : BigDecimal.ZERO);
            vo.setTodayBalance(summary.getNetBalance() != null ? summary.getNetBalance() : BigDecimal.ZERO);
            vo.setTodayUrine(summary.getUrineOutput() != null ? summary.getUrineOutput() : BigDecimal.ZERO);
            vo.setTodayIv(summary.getIvIntake() != null ? summary.getIvIntake() : BigDecimal.ZERO);
        } else {
            vo.setTodayIntake(BigDecimal.ZERO);
            vo.setTodayOutput(BigDecimal.ZERO);
            vo.setTodayBalance(BigDecimal.ZERO);
            vo.setTodayUrine(BigDecimal.ZERO);
            vo.setTodayIv(BigDecimal.ZERO);
        }

        // 滚动24小时统计指标（从当前时间往前倒推24小时）
        BigDecimal urine24h = (stat24h != null && stat24h.hasRecords) ? stat24h.urine : vo.getTodayUrine();
        BigDecimal iv24h = (stat24h != null && stat24h.hasRecords) ? stat24h.iv : vo.getTodayIv();
        BigDecimal in24h = (stat24h != null && stat24h.hasRecords) ? stat24h.totalIn : vo.getTodayIntake();
        BigDecimal out24h = (stat24h != null && stat24h.hasRecords) ? stat24h.totalOut : vo.getTodayOutput();
        BigDecimal balance24h = in24h.subtract(out24h);

        vo.setLast24hUrine(urine24h);
        vo.setLast24hIntake(in24h);
        vo.setLast24hOutput(out24h);
        vo.setLast24hBalance(balance24h);

        // 规则1：24小时内（从当前时间往前倒推24小时）尿量 < 400ml，标红
        // T1-10 / T1-11：仅对开启测出入量医嘱且入院已满12小时的患者触发少尿预警，彻底消除新入院与不测患者的假报警
        boolean needIo = p.getNeedIoRecord() == null || p.getNeedIoRecord() == 1;
        boolean admittedUnder12Hours = false;
        if (p.getCreateTime() != null) {
            LocalDateTime now = LocalDateTime.now();
            LocalDateTime created = LocalDateTime.ofInstant(p.getCreateTime().toInstant(), java.time.ZoneId.systemDefault());
            boolean admittedTodayOrLater = p.getAdmissionDate() == null
                    || !p.getAdmissionDate().isBefore(now.toLocalDate());
            if (admittedTodayOrLater && Duration.between(created, now).toHours() < 12) {
                admittedUnder12Hours = true;
            }
        }
        boolean urineAlert = needIo && !admittedUnder12Hours && urine24h.compareTo(new BigDecimal("400")) < 0;

        // 规则2：入量-出量差值 > 1000ml，标红（仅测出入量患者）
        boolean balanceAlert = needIo && (vo.getTodayBalance().compareTo(new BigDecimal("1000")) > 0
                || balance24h.compareTo(new BigDecimal("1000")) > 0);

        // 规则3：入量中静脉输液 > 3000ml，标黄色（仅测出入量患者）
        boolean ivAlert = needIo && (vo.getTodayIv().compareTo(new BigDecimal("3000")) > 0
                || iv24h.compareTo(new BigDecimal("3000")) > 0);

        vo.setIsUrineAlert(urineAlert);
        vo.setIsBalanceAlert(balanceAlert);
        vo.setIsIvAlert(ivAlert);
        vo.setIsAbnormal(needIo && (urineAlert || balanceAlert || ivAlert));

        StringBuilder reason = new StringBuilder();
        if (urineAlert) {
            if (urine24h.compareTo(BigDecimal.ZERO) == 0) {
                reason.append("24h无尿/少尿(尿量:0ml<400ml/标红) ");
            } else {
                reason.append("24h少尿(尿量:").append(urine24h).append("ml<400ml/标红) ");
            }
        }
        if (balanceAlert) {
            BigDecimal dispBal = vo.getTodayBalance().compareTo(new BigDecimal("1000")) > 0 ? vo.getTodayBalance() : balance24h;
            reason.append("差值过大(+").append(dispBal).append("ml>1000ml/标红) ");
        }
        if (ivAlert) {
            BigDecimal dispIv = vo.getTodayIv().compareTo(new BigDecimal("3000")) > 0 ? vo.getTodayIv() : iv24h;
            reason.append("静脉输液过量(").append(dispIv).append("ml>3000ml/标黄) ");
        }
        vo.setAbnormalReason(reason.toString().trim());

        return vo;
    }
}
