package com.patient.io.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.patient.io.common.BusinessException;
import com.patient.io.common.TenantContext;
import com.patient.io.entity.DailySummary;
import com.patient.io.entity.InfusionRecord;
import com.patient.io.entity.IntakeRecord;
import com.patient.io.entity.OutputRecord;
import com.patient.io.entity.RecordCorrectionRequest;
import com.patient.io.entity.ShiftHandover;
import com.patient.io.mapper.DailySummaryMapper;
import com.patient.io.mapper.InfusionRecordMapper;
import com.patient.io.mapper.IntakeRecordMapper;
import com.patient.io.mapper.OutputRecordMapper;
import com.patient.io.mapper.PatientOverviewMapper;
import com.patient.io.mapper.RecordCorrectionRequestMapper;
import com.patient.io.mapper.ShiftHandoverMapper;
import com.patient.io.vo.PatientWithWardVO;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 患者 360 概览。
 *
 * 过去看一个患者要在看板、查房、补液、患者档案之间跳 3~4 次，
 * 回来还要重新选病区。这里一次把「这人现在什么情况」拼齐，抽屉里就能看完。
 */
@Slf4j
@Service
public class PatientOverviewService {

    @Autowired
    private PatientOverviewMapper patientOverviewMapper;

    @Autowired
    private DailySummaryMapper dailySummaryMapper;

    @Autowired
    private InfusionRecordMapper infusionRecordMapper;

    @Autowired
    private ShiftHandoverMapper shiftHandoverMapper;

    @Autowired
    private RecordCorrectionRequestMapper recordCorrectionRequestMapper;

    @Autowired
    private IntakeRecordMapper intakeRecordMapper;

    @Autowired
    private OutputRecordMapper outputRecordMapper;

    public Map<String, Object> overview(Long patientId) {
        PatientWithWardVO patient = patientOverviewMapper.selectPatientWithWard(patientId);
        if (patient == null) {
            throw new BusinessException("患者不存在或已出院归档");
        }

        // 租户兜底：非超管只能看本院患者
        Long hospitalId = TenantContext.getHospitalId();
        if (hospitalId != null && !hospitalId.equals(patient.getHospitalId())) {
            throw new BusinessException(403, "无权查看其他医院的患者");
        }

        Map<String, Object> result = new LinkedHashMap<>();
        Map<String, Object> base = new LinkedHashMap<>();
        base.put("id", patient.getId());
        base.put("patientName", patient.getPatientName());
        base.put("bedNo", patient.getBedNo());
        base.put("hospitalNo", patient.getHospitalNo());
        base.put("gender", patient.getGender() == null ? null : patient.getGender().longValue());
        base.put("age", patient.getAge());
        base.put("wardId", patient.getWardId());
        base.put("wardName", patient.getWardName());
        base.put("building", patient.getBuilding());
        base.put("diagnosis", patient.getDiagnosis());
        base.put("nursingLevel", patient.getNursingLevel());
        base.put("admissionDate", patient.getAdmissionDate() == null ? null : patient.getAdmissionDate().toString());
        base.put("weight", patient.getWeight());
        base.put("drainageTubes", patient.getDrainageTubes());
        base.put("status", patient.getStatus() == null ? null : patient.getStatus().longValue());
        result.put("patient", base);

        // 责任护士
        List<String> nurseNames = patientOverviewMapper.selectResponsibleNurseNames(patientId);
        if (nurseNames == null) {
            nurseNames = Collections.emptyList();
        }
        result.put("nurses", nurseNames);
        result.put("assigned", !nurseNames.isEmpty());

        // 近 7 天出入量
        List<DailySummary> summaries = dailySummaryMapper.selectList(new LambdaQueryWrapper<DailySummary>()
                .eq(DailySummary::getPatientId, patientId)
                .ge(DailySummary::getRecordDate, LocalDate.now().minusDays(6))
                .orderByAsc(DailySummary::getRecordDate));
        List<Map<String, Object>> trend = new ArrayList<>();
        for (DailySummary s : summaries) {
            Map<String, Object> point = new LinkedHashMap<>();
            point.put("date", s.getRecordDate() == null ? null : s.getRecordDate().toString());
            point.put("intake", s.getTotalIntake());
            point.put("output", s.getTotalOutput());
            point.put("net", s.getNetBalance());
            point.put("urine", s.getUrineOutput());
            point.put("abnormal", s.getIsAbnormal() == null ? null : s.getIsAbnormal().longValue());
            trend.add(point);
        }
        result.put("trend", trend);

        Map<String, Object> today = new LinkedHashMap<>();
        if (!summaries.isEmpty()) {
            DailySummary last = summaries.get(summaries.size() - 1);
            today.put("date", last.getRecordDate() == null ? null : last.getRecordDate().toString());
            today.put("intake", last.getTotalIntake());
            today.put("output", last.getTotalOutput());
            today.put("net", last.getNetBalance());
            today.put("urine", last.getUrineOutput());
            today.put("abnormal", last.getIsAbnormal() == null ? null : last.getIsAbnormal().longValue());
        }
        result.put("today", today);

        // 在滴补液（@TableLogic 自动追加 is_deleted = 0）
        List<InfusionRecord> infusions = infusionRecordMapper.selectList(new LambdaQueryWrapper<InfusionRecord>()
                .eq(InfusionRecord::getPatientId, patientId)
                .eq(InfusionRecord::getStatus, "INFUSING")
                .orderByAsc(InfusionRecord::getEstimatedEndTime));
        List<Map<String, Object>> infusionList = new ArrayList<>();
        for (InfusionRecord i : infusions) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", i.getId());
            item.put("capacity", i.getCapacity());
            item.put("usageType", i.getUsageType());
            item.put("startTime", formatLocalDateTime(i.getStartTime()));
            item.put("estimatedEndTime", formatLocalDateTime(i.getEstimatedEndTime()));
            item.put("nurseName", i.getNurseName());
            LocalDateTime end = i.getEstimatedEndTime();
            item.put("remainingMinutes", end == null ? null : Duration.between(LocalDateTime.now(), end).toMinutes());
            infusionList.add(item);
        }
        result.put("infusions", infusionList);

        // 最近 3 次交班（本病区）
        Long wardId = patient.getWardId();
        List<ShiftHandover> handovers = wardId == null ? Collections.emptyList()
                : shiftHandoverMapper.selectList(new LambdaQueryWrapper<ShiftHandover>()
                .eq(ShiftHandover::getWardId, wardId)
                .orderByDesc(ShiftHandover::getShiftDate, ShiftHandover::getId)
                .last("LIMIT 3"));
        List<Map<String, Object>> handoverList = new ArrayList<>();
        for (ShiftHandover h : handovers) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", h.getId());
            item.put("shiftDate", h.getShiftDate() == null ? null : h.getShiftDate().toString());
            item.put("shiftType", h.getShiftType());
            item.put("status", h.getStatus());
            item.put("submitByName", h.getSubmitByName());
            item.put("submitTime", formatLocalDateTime(h.getSubmitTime()));
            item.put("receiverName", h.getReceiverName());
            item.put("receiveTime", formatLocalDateTime(h.getReceiveTime()));
            String memo = h.getMemo() == null ? "" : h.getMemo();
            item.put("memo", memo.length() > 80 ? memo.substring(0, 80) + "…" : memo);
            handoverList.add(item);
        }
        result.put("handovers", handoverList);

        // 未处理反馈
        Long pending = recordCorrectionRequestMapper.selectCount(new LambdaQueryWrapper<RecordCorrectionRequest>()
                .eq(RecordCorrectionRequest::getPatientId, patientId)
                .eq(RecordCorrectionRequest::getStatus, "PENDING"));
        result.put("pendingFeedback", pending == null ? 0 : pending.intValue());

        // 今日记录条数
        LocalDate nowDate = LocalDate.now();
        Long intakeCount = intakeRecordMapper.selectCount(new LambdaQueryWrapper<IntakeRecord>()
                .eq(IntakeRecord::getPatientId, patientId)
                .eq(IntakeRecord::getRecordDate, nowDate));
        Long outputCount = outputRecordMapper.selectCount(new LambdaQueryWrapper<OutputRecord>()
                .eq(OutputRecord::getPatientId, patientId)
                .eq(OutputRecord::getRecordDate, nowDate));
        Map<String, Object> recordCount = new LinkedHashMap<>();
        recordCount.put("intake", intakeCount == null ? 0 : intakeCount.intValue());
        recordCount.put("output", outputCount == null ? 0 : outputCount.intValue());
        result.put("recordCount", recordCount);

        return result;
    }

    private static String formatLocalDateTime(LocalDateTime dt) {
        return dt == null ? null : dt.toString().replace('T', ' ');
    }

    /** 供前端格式化使用 */
    public static String formatAmount(BigDecimal v) {
        return v == null ? "0" : v.stripTrailingZeros().toPlainString();
    }
}
