package com.patient.io.service.impl;

import cn.hutool.core.collection.CollUtil;
import cn.hutool.core.util.StrUtil;
import com.alibaba.fastjson2.JSON;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.patient.io.common.BusinessException;
import com.patient.io.common.UserContext;
import com.patient.io.dto.InfusionCreateDTO;
import com.patient.io.dto.InfusionDrugDTO;
import com.patient.io.dto.InfusionEndDTO;
import com.patient.io.dto.InfusionPatrolDTO;
import com.patient.io.entity.*;
import com.patient.io.mapper.*;
import com.patient.io.service.InfusionService;
import com.patient.io.util.ClinicalDateUtil;
import com.patient.io.vo.InfusionVO;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.BeanUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class InfusionServiceImpl implements InfusionService {

    private final InfusionRecordMapper infusionRecordMapper;
    private final InfusionImageMapper infusionImageMapper;
    private final IntakeRecordMapper intakeRecordMapper;
    private final PatientMapper patientMapper;
    private final NurseMapper nurseMapper;
    private final SysUserMapper sysUserMapper;
    private final SysAdminUserMapper sysAdminUserMapper;
    private final DrugDictMapper drugDictMapper;
    private final InfusionPatrolMapper infusionPatrolMapper;
    private final WardMapper wardMapper;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Long createInfusion(InfusionCreateDTO dto) {
        Patient patient = patientMapper.selectById(dto.getPatientId());
        if (patient == null || patient.getStatus() != 1) {
            throw new BusinessException("患者不存在或已出院");
        }

        // 获取操作护士信息
        Long currentUserId = UserContext.getUserId();
        String nurseName = "责任护士";
        Long nurseId = 1L;
        if (currentUserId != null) {
            SysUser user = sysUserMapper.selectById(currentUserId);
            if (user != null && user.getBindRefId() != null) {
                Nurse nurse = nurseMapper.selectById(user.getBindRefId());
                if (nurse != null) {
                    nurseId = nurse.getId();
                    nurseName = nurse.getRealName();
                }
            }
        }

        // 结构化用药：药品字典选择结果，同时拼出可读文本兼容历史报表
        // 药品文本在前，自由备注（如滴速）在后；都为空时保持为空，兼容旧客户端
        String drugJson = buildDrugJson(dto.getDrugs());
        String drugsText = buildDrugText(dto.getDrugs());
        String extraRemark = StrUtil.trimToNull(dto.getRemark());
        String drugText;
        if (drugsText != null) {
            drugText = extraRemark != null ? drugsText + " | " + extraRemark : drugsText;
        } else {
            drugText = extraRemark;
        }

        // 1. 如果勾选了同步写入入量记录，先写入 intake_record
        Long intakeRecordId = null;
        if (Boolean.TRUE.equals(dto.getSyncToIntake())) {
            IntakeRecord intake = new IntakeRecord();
            intake.setPatientId(patient.getId());
            intake.setWardId(patient.getWardId());
            intake.setIntakeType("IV");
            intake.setSubType("CUSTOM");
            intake.setItemName((StrUtil.isNotBlank(dto.getUsageType()) ? dto.getUsageType() : "ivg") + " (补液)");
            intake.setAmount(BigDecimal.valueOf(dto.getCapacity()));
            LocalDateTime intakeTime = dto.getStartTime() != null ? dto.getStartTime() : LocalDateTime.now();
            Ward ward = patient.getWardId() != null ? wardMapper.selectById(patient.getWardId()) : null;
            int cutoffHour = ClinicalDateUtil.normalizeCutoffHour(ward != null ? ward.getIoCutoffHour() : null);
            intake.setRecordTime(intakeTime);
            intake.setRecordDate(ClinicalDateUtil.resolveClinicalDate(intakeTime, cutoffHour));
            intake.setRecorderId(currentUserId != null ? currentUserId : 1L);
            intake.setRecorderRole("NURSE");
            intake.setRemark("由补液记录单自动生成" + (StrUtil.isNotBlank(drugText) ? ": " + drugText : ""));
            intakeRecordMapper.insert(intake);
            intakeRecordId = intake.getId();
        }

        // 2. 插入补液记录
        InfusionRecord record = new InfusionRecord();
        record.setHospitalId(patient.getHospitalId() != null ? patient.getHospitalId() : 1L);
        record.setWardId(patient.getWardId());
        record.setBedId(patient.getBedId());
        record.setBedNo(patient.getBedNo());
        record.setPatientId(patient.getId());
        record.setPatientName(patient.getPatientName());
        record.setCapacity(dto.getCapacity());
        record.setUsageType(dto.getUsageType());
        LocalDateTime start = dto.getStartTime() != null ? dto.getStartTime() : LocalDateTime.now();
        LocalDateTime estEnd = dto.getEstimatedEndTime();
        if (start != null && estEnd != null && estEnd.isBefore(start)) {
            if (Duration.between(estEnd, start).toHours() < 24) {
                estEnd = estEnd.plusDays(1);
            }
        }
        record.setStartTime(start);
        record.setEstimatedEndTime(estEnd);
        record.setStatus("INFUSING");
        record.setActualIntakeAmount(dto.getCapacity());
        record.setIsSyncedIntake(intakeRecordId != null ? 1 : 0);
        record.setIntakeRecordId(intakeRecordId);
        record.setNurseId(nurseId);
        record.setNurseName(nurseName);
        record.setRemark(drugText);
        record.setDrugJson(drugJson);
        infusionRecordMapper.insert(record);

        // 3. 关联保存图片
        if (CollUtil.isNotEmpty(dto.getImageUrls())) {
            for (String url : dto.getImageUrls()) {
                if (StrUtil.isNotBlank(url)) {
                    InfusionImage img = new InfusionImage();
                    img.setHospitalId(record.getHospitalId());
                    img.setInfusionId(record.getId());
                    img.setFileName("infusion_proof.jpg");
                    img.setObjectKey(url);
                    img.setFileUrl(url);
                    img.setUploadUserId(currentUserId != null ? currentUserId : 1L);
                    infusionImageMapper.insert(img);
                }
            }
        }

        return record.getId();
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void endInfusion(InfusionEndDTO dto) {
        InfusionRecord record = infusionRecordMapper.selectById(dto.getInfusionId());
        if (record == null) {
            throw new BusinessException("补液记录不存在");
        }
        if (!"INFUSING".equals(record.getStatus())) {
            throw new BusinessException("该补液记录已结束，请勿重复操作");
        }

        Long currentUserId = UserContext.getUserId();
        String endNurseName = "当班护士";
        Long endNurseId = 1L;
        if (currentUserId != null) {
            SysUser user = sysUserMapper.selectById(currentUserId);
            if (user != null && user.getBindRefId() != null) {
                Nurse nurse = nurseMapper.selectById(user.getBindRefId());
                if (nurse != null) {
                    endNurseId = nurse.getId();
                    endNurseName = nurse.getRealName();
                }
            }
        }

        LocalDateTime actualEnd = dto.getActualEndTime() != null ? dto.getActualEndTime() : LocalDateTime.now();
        record.setActualEndTime(actualEnd);
        record.setStatus(StrUtil.isNotBlank(dto.getStatus()) ? dto.getStatus() : "COMPLETED");
        record.setEndNurseId(endNurseId);
        record.setEndNurseName(endNurseName);

        if (dto.getActualIntakeAmount() != null) {
            record.setActualIntakeAmount(dto.getActualIntakeAmount());

            // 同步调整关联的入量记录
            if (record.getIntakeRecordId() != null) {
                IntakeRecord intake = intakeRecordMapper.selectById(record.getIntakeRecordId());
                if (intake != null) {
                    intake.setAmount(BigDecimal.valueOf(dto.getActualIntakeAmount()));
                    if (StrUtil.isNotBlank(dto.getRemark())) {
                        intake.setRemark(intake.getRemark() + " (拔针调整: " + dto.getRemark() + ")");
                    }
                    intakeRecordMapper.updateById(intake);
                }
            }
        }

        if (StrUtil.isNotBlank(dto.getRemark())) {
            record.setRemark(StrUtil.isNotBlank(record.getRemark()) ? record.getRemark() + " | " + dto.getRemark() : dto.getRemark());
        }

        infusionRecordMapper.updateById(record);
    }

    @Override
    public List<InfusionVO> listActiveInfusions(Long wardId) {
        LambdaQueryWrapper<InfusionRecord> wrapper = new LambdaQueryWrapper<>();
        if (wardId != null && wardId > 0) {
            wrapper.eq(InfusionRecord::getWardId, wardId);
        }
        wrapper.eq(InfusionRecord::getStatus, "INFUSING")
                .orderByAsc(InfusionRecord::getEstimatedEndTime);

        List<InfusionRecord> list = infusionRecordMapper.selectList(wrapper);
        return convertToVOList(list);
    }

    @Override
    public List<InfusionVO> listCompletedInfusions(Long wardId, LocalDate date) {
        if (date == null) {
            date = LocalDate.now();
        }
        LambdaQueryWrapper<InfusionRecord> wrapper = new LambdaQueryWrapper<>();
        if (wardId != null && wardId > 0) {
            wrapper.eq(InfusionRecord::getWardId, wardId);
        }
        wrapper.in(InfusionRecord::getStatus, Arrays.asList("COMPLETED", "STOPPED"))
                .ge(InfusionRecord::getActualEndTime, date.atStartOfDay())
                .le(InfusionRecord::getActualEndTime, date.atTime(23, 59, 59))
                .orderByDesc(InfusionRecord::getActualEndTime);

        List<InfusionRecord> list = infusionRecordMapper.selectList(wrapper);
        return convertToVOList(list);
    }

    @Override
    public List<InfusionVO> listPatientHistory(Long patientId) {
        LambdaQueryWrapper<InfusionRecord> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(InfusionRecord::getPatientId, patientId)
                .orderByDesc(InfusionRecord::getStartTime);

        List<InfusionRecord> list = infusionRecordMapper.selectList(wrapper);
        return convertToVOList(list);
    }

    @Override
    public Page<InfusionVO> pageInfusions(Long wardId, String bedNo, String patientName, String keyword,
                                          String drugName, String nurseName, String status,
                                          LocalDate startDate, LocalDate endDate,
                                          String usageType, Boolean hasDrug, Boolean syncedIntake,
                                          long current, long size) {
        LambdaQueryWrapper<InfusionRecord> wrapper = new LambdaQueryWrapper<>();
        if (wardId != null && wardId > 0) {
            wrapper.eq(InfusionRecord::getWardId, wardId);
        }
        if (StrUtil.isNotBlank(bedNo)) {
            wrapper.like(InfusionRecord::getBedNo, bedNo.trim());
        }
        if (StrUtil.isNotBlank(patientName)) {
            wrapper.like(InfusionRecord::getPatientName, patientName.trim());
        }
        // 一个搜索框同时搜床号和姓名：必须包一层 OR，否则变成「床号含 X 且姓名含 X」，永远查不到
        if (StrUtil.isNotBlank(keyword)) {
            String kw = keyword.trim();
            wrapper.and(w -> w.like(InfusionRecord::getBedNo, kw)
                    .or().like(InfusionRecord::getPatientName, kw));
        }
        // 药品名称模糊查询：同时兼容结构化 drug_json 与历史 remark 文本
        if (StrUtil.isNotBlank(drugName)) {
            String dn = drugName.trim();
            wrapper.and(w -> w.like(InfusionRecord::getDrugJson, dn)
                    .or().like(InfusionRecord::getRemark, dn));
        }
        // 责任护士模糊查询：同时匹配经办护士与拔针护士
        if (StrUtil.isNotBlank(nurseName)) {
            String nn = nurseName.trim();
            wrapper.and(w -> w.like(InfusionRecord::getNurseName, nn)
                    .or().like(InfusionRecord::getEndNurseName, nn));
        }
        if (StrUtil.isNotBlank(status)) {
            wrapper.eq(InfusionRecord::getStatus, status.trim());
        }
        if (startDate != null) {
            wrapper.ge(InfusionRecord::getStartTime, startDate.atStartOfDay());
        }
        if (endDate != null) {
            wrapper.le(InfusionRecord::getStartTime, endDate.atTime(23, 59, 59));
        }
        if (StrUtil.isNotBlank(usageType)) {
            wrapper.eq(InfusionRecord::getUsageType, usageType.trim());
        }
        // 有没有结构化药品：这是覆盖率治理期最常用的筛选项
        if (hasDrug != null) {
            if (hasDrug) {
                wrapper.isNotNull(InfusionRecord::getDrugJson).ne(InfusionRecord::getDrugJson, "");
            } else {
                wrapper.and(w -> w.isNull(InfusionRecord::getDrugJson).or().eq(InfusionRecord::getDrugJson, ""));
            }
        }
        if (syncedIntake != null) {
            wrapper.eq(InfusionRecord::getIsSyncedIntake, syncedIntake ? 1 : 0);
        }
        wrapper.orderByDesc(InfusionRecord::getStartTime);

        Page<InfusionRecord> page = new Page<>(current, size);
        Page<InfusionRecord> recordPage = infusionRecordMapper.selectPage(page, wrapper);

        Page<InfusionVO> voPage = new Page<>(current, size, recordPage.getTotal());
        voPage.setRecords(convertToVOList(recordPage.getRecords()));
        return voPage;
    }

    @Override
    public InfusionVO getInfusionDetail(Long id) {
        InfusionRecord record = infusionRecordMapper.selectById(id);
        if (record == null) {
            return null;
        }
        List<InfusionVO> voList = convertToVOList(Collections.singletonList(record));
        return CollUtil.isNotEmpty(voList) ? voList.get(0) : null;
    }

    @Override
    public Map<String, Object> drugCoverage() {
        long total = infusionRecordMapper.selectCount(new LambdaQueryWrapper<InfusionRecord>()
                .eq(InfusionRecord::getIsDeleted, 0));
        long withDrug = infusionRecordMapper.selectCount(new LambdaQueryWrapper<InfusionRecord>()
                .eq(InfusionRecord::getIsDeleted, 0)
                .isNotNull(InfusionRecord::getDrugJson)
                .ne(InfusionRecord::getDrugJson, ""));

        Map<String, Object> result = new HashMap<>();
        result.put("total", total);
        result.put("withDrug", withDrug);
        // 保留一位小数，前端直接当进度条用
        result.put("coverage", total == 0 ? 0.0 : Math.round(withDrug * 1000.0 / total) / 10.0);
        return result;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public InfusionPatrol addPatrol(Long infusionId, InfusionPatrolDTO dto) {
        InfusionRecord record = infusionRecordMapper.selectById(infusionId);
        if (record == null) {
            throw new BusinessException("补液记录不存在");
        }
        if (!"INFUSING".equals(record.getStatus())) {
            throw new BusinessException("该补液已结束，无需巡视打卡");
        }
        if (dto == null) {
            dto = new InfusionPatrolDTO();
        }

        Long currentUserId = UserContext.getUserId();
        String userType = UserContext.getUserType();
        Long nurseId = currentUserId;
        String nurseName = "当班护士";
        if (currentUserId != null) {
            UserContext.CurrentUserInfo info = UserContext.get();
            if (info != null && StrUtil.isNotBlank(info.getOpenid())) {
                // 小程序微信登录必带 openid：通过 sys_user.bind_ref_id 还原真实护士 ID
                SysUser user = sysUserMapper.selectById(currentUserId);
                if (user != null && user.getBindRefId() != null) {
                    Nurse nurse = nurseMapper.selectById(user.getBindRefId());
                    if (nurse != null) {
                        nurseId = nurse.getId();
                        nurseName = nurse.getRealName();
                    }
                }
            } else if ("ADMIN".equalsIgnoreCase(userType)) {
                SysAdminUser admin = sysAdminUserMapper.selectById(currentUserId);
                if (admin != null && StrUtil.isNotBlank(admin.getRealName())) {
                    nurseName = admin.getRealName();
                }
            } else {
                Nurse direct = nurseMapper.selectById(currentUserId);
                if (direct != null) {
                    nurseId = direct.getId();
                    nurseName = direct.getRealName();
                }
            }
        }

        // 滴速超常规范围（<15 或 >100 滴/分）自动提醒标记异常
        String status = StrUtil.isNotBlank(dto.getStatus()) ? dto.getStatus().trim().toUpperCase() : "NORMAL";
        String abnormalReason = dto.getAbnormalReason() != null ? dto.getAbnormalReason().trim() : null;
        if (dto.getDripRate() != null && (dto.getDripRate() < 15 || dto.getDripRate() > 100)) {
            status = "ABNORMAL";
            String autoTip = dto.getDripRate() < 15 ? "滴速偏慢(<15滴/分)" : "滴速偏快(>100滴/分)";
            abnormalReason = StrUtil.isBlank(abnormalReason) ? autoTip
                    : (abnormalReason.contains("滴速") ? abnormalReason : abnormalReason + "；" + autoTip);
        }

        InfusionPatrol patrol = new InfusionPatrol();
        patrol.setHospitalId(record.getHospitalId() != null ? record.getHospitalId() : 1L);
        patrol.setWardId(record.getWardId());
        patrol.setInfusionId(record.getId());
        patrol.setPatientId(record.getPatientId());
        patrol.setBedNo(record.getBedNo());
        patrol.setPatientName(record.getPatientName());
        patrol.setDripRate(dto.getDripRate());
        patrol.setDripUnit("ML_H".equalsIgnoreCase(dto.getDripUnit()) ? "ML_H" : "DROP_MIN");
        patrol.setRemainingMl(dto.getRemainingMl());
        patrol.setStatus(status);
        patrol.setAbnormalReason(abnormalReason);
        patrol.setRemark(dto.getRemark() != null ? dto.getRemark().trim() : null);
        patrol.setNurseId(nurseId);
        patrol.setNurseName(nurseName);
        patrol.setPatrolTime(LocalDateTime.now());
        patrol.setCreateTime(LocalDateTime.now());
        infusionPatrolMapper.insert(patrol);
        return patrol;
    }

    @Override
    public List<InfusionPatrol> listPatrols(Long infusionId) {
        return infusionPatrolMapper.selectList(new LambdaQueryWrapper<InfusionPatrol>()
                .eq(InfusionPatrol::getInfusionId, infusionId)
                .orderByDesc(InfusionPatrol::getPatrolTime)
                .orderByDesc(InfusionPatrol::getId));
    }

    private List<InfusionVO> convertToVOList(List<InfusionRecord> records) {
        if (CollUtil.isEmpty(records)) {
            return Collections.emptyList();
        }

        List<Long> ids = records.stream().map(InfusionRecord::getId).collect(Collectors.toList());
        LambdaQueryWrapper<InfusionImage> imgWrapper = new LambdaQueryWrapper<>();
        imgWrapper.in(InfusionImage::getInfusionId, ids);
        List<InfusionImage> images = infusionImageMapper.selectList(imgWrapper);

        Map<Long, List<String>> imageMap = images.stream().collect(
                Collectors.groupingBy(InfusionImage::getInfusionId,
                        Collectors.mapping(InfusionImage::getFileUrl, Collectors.toList()))
        );

        Map<Long, List<InfusionPatrol>> patrolMap = new HashMap<>();
        try {
            List<InfusionPatrol> patrols = infusionPatrolMapper.selectList(new LambdaQueryWrapper<InfusionPatrol>()
                    .in(InfusionPatrol::getInfusionId, ids)
                    .orderByDesc(InfusionPatrol::getPatrolTime));
            for (InfusionPatrol p : patrols) {
                patrolMap.computeIfAbsent(p.getInfusionId(), k -> new ArrayList<>()).add(p);
            }
        } catch (Exception e) {
            log.debug("读取补液巡视记录跳过: {}", e.getMessage());
        }

        LocalDateTime now = LocalDateTime.now();

        return records.stream().map(record -> {
            InfusionVO vo = new InfusionVO();
            BeanUtils.copyProperties(record, vo);
            vo.setImageUrls(imageMap.getOrDefault(record.getId(), Collections.emptyList()));
            vo.setDrugs(parseDrugJson(record.getDrugJson()));

            List<InfusionPatrol> pList = patrolMap.getOrDefault(record.getId(), Collections.emptyList());
            vo.setPatrolCount(pList.size());
            if (!pList.isEmpty()) {
                InfusionPatrol latest = pList.get(0);
                vo.setLastPatrolTime(latest.getPatrolTime());
                vo.setLastPatrolStatus(latest.getStatus());
                long mins = latest.getPatrolTime() != null ? Duration.between(latest.getPatrolTime(), now).toMinutes() : 0L;
                vo.setMinutesSinceLastPatrol(Math.max(0L, mins));
            } else if ("INFUSING".equals(record.getStatus()) && record.getStartTime() != null) {
                long mins = Duration.between(record.getStartTime(), now).toMinutes();
                vo.setMinutesSinceLastPatrol(Math.max(0L, mins));
            } else {
                vo.setMinutesSinceLastPatrol(0L);
            }
            vo.setNeedPatrol("INFUSING".equals(record.getStatus())
                    && vo.getMinutesSinceLastPatrol() != null
                    && vo.getMinutesSinceLastPatrol() >= 60);

            if ("INFUSING".equals(record.getStatus())) {
                LocalDateTime start = record.getStartTime();
                LocalDateTime estEnd = record.getEstimatedEndTime();

                if (estEnd != null) {
                    if (start != null && estEnd.isBefore(start) && Duration.between(estEnd, start).toHours() < 24) {
                        estEnd = estEnd.plusDays(1);
                    }
                    long remainingMin = Duration.between(now, estEnd).toMinutes();
                    vo.setRemainingMinutes(remainingMin);
                    vo.setIsTimeout(remainingMin < 0);

                    if (start != null && estEnd.isAfter(start)) {
                        long totalSec = Duration.between(start, estEnd).getSeconds();
                        long elapsedSec = Duration.between(start, now).getSeconds();
                        if (totalSec > 0) {
                            int percent = (int) Math.min(100, Math.max(0, (elapsedSec * 100) / totalSec));
                            vo.setProgressPercent(percent);
                        } else {
                            vo.setProgressPercent(0);
                        }
                    }
                }
            } else {
                vo.setProgressPercent(100);
                vo.setRemainingMinutes(0L);
                vo.setIsTimeout(false);
            }

            return vo;
        }).collect(Collectors.toList());
    }

    /**
     * 解析持久化的用药 JSON；历史记录没有该字段时返回空集合，由前端回退到 remark 文本
     */
    private List<InfusionDrugDTO> parseDrugJson(String json) {
        if (StrUtil.isBlank(json)) {
            return Collections.emptyList();
        }
        try {
            List<InfusionDrugDTO> list = JSON.parseArray(json, InfusionDrugDTO.class);
            return list == null ? Collections.emptyList() : list;
        } catch (Exception e) {
            return Collections.emptyList();
        }
    }

    /**
     * 结构化用药 -> JSON（用于持久化与后续统计）
     */
    private String buildDrugJson(List<InfusionDrugDTO> drugs) {        if (CollUtil.isEmpty(drugs)) {
            return null;
        }
        List<InfusionDrugDTO> valid = drugs.stream()
                .filter(d -> d != null && StrUtil.isNotBlank(d.getName()))
                .collect(Collectors.toList());
        return valid.isEmpty() ? null : JSON.toJSONString(valid);
    }

    /**
     * 结构化用药 -> 可读文本，如「0.9%氯化钠注射液 250ml:2.25g 250ml + 注射用头孢曲松钠 1.0g 1支」
     * 同时累加字典使用频次，越常用的药在联想列表越靠前
     */
    private String buildDrugText(List<InfusionDrugDTO> drugs) {
        if (CollUtil.isEmpty(drugs)) {
            return null;
        }
        List<String> parts = new ArrayList<>();
        for (InfusionDrugDTO d : drugs) {
            if (d == null || StrUtil.isBlank(d.getName())) {
                continue;
            }
            StringBuilder sb = new StringBuilder(d.getName().trim());
            if (StrUtil.isNotBlank(d.getSpec())) {
                sb.append(' ').append(d.getSpec().trim());
            }
            if (StrUtil.isNotBlank(d.getDose())) {
                sb.append(' ').append(d.getDose().trim());
                if (StrUtil.isNotBlank(d.getUnit())) {
                    sb.append(d.getUnit().trim());
                }
            }
            parts.add(sb.toString());
            if (d.getId() != null && !Boolean.TRUE.equals(d.getManual())) {
                try {
                    drugDictMapper.increaseUseCount(d.getId());
                } catch (Exception ignored) {
                    // 频次累加失败不影响主流程
                }
            }
        }
        return parts.isEmpty() ? null : String.join(" + ", parts);
    }
}
