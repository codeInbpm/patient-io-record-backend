package com.patient.io.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.patient.io.common.BusinessException;
import com.patient.io.common.UserContext;
import com.patient.io.dto.CorrectionRequestDTO;
import com.patient.io.dto.SymptomAlertDTO;
import com.patient.io.entity.IntakeRecord;
import com.patient.io.entity.OutputRecord;
import com.patient.io.entity.Patient;
import com.patient.io.entity.RecordCorrectionRequest;
import com.patient.io.mapper.IntakeRecordMapper;
import com.patient.io.mapper.OutputRecordMapper;
import com.patient.io.mapper.PatientMapper;
import com.patient.io.mapper.RecordCorrectionRequestMapper;
import com.patient.io.vo.CorrectionRequestVO;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;

/**
 * 「这条记错了」待核对请求
 *
 * 设计原则：患者端不开放编辑历史记录（一开放，整套数据的可信度就没了），
 * 但患者必须有一个说话的地方——提交请求，护士核对后由护士修正，全程留痕。
 */
@Slf4j
@Service
public class RecordCorrectionService {

    @Autowired
    private RecordCorrectionRequestMapper correctionRequestMapper;

    @Autowired
    private IntakeRecordMapper intakeRecordMapper;

    @Autowired
    private OutputRecordMapper outputRecordMapper;

    @Autowired
    private PatientMapper patientMapper;

    @Autowired
    private FluidRecordService fluidRecordService;

    @Autowired
    private RecordAuditService recordAuditService;

    /**
     * 患者提交核对请求
     */
    public void submit(CorrectionRequestDTO dto) {
        boolean isIntake = "INTAKE".equals(dto.getCategory());

        Long patientId;
        BigDecimal amount;
        String itemName;
        LocalDateTime recordTime;
        String remark;

        if (isIntake) {
            IntakeRecord record = intakeRecordMapper.selectById(dto.getRecordId());
            if (record == null) {
                throw new BusinessException("这条记录已不存在，可能已被撤销");
            }
            patientId = record.getPatientId();
            amount = record.getAmount();
            itemName = record.getItemName();
            recordTime = record.getRecordTime();
            remark = record.getRemark();
        } else {
            OutputRecord record = outputRecordMapper.selectById(dto.getRecordId());
            if (record == null) {
                throw new BusinessException("这条记录已不存在，可能已被撤销");
            }
            patientId = record.getPatientId();
            amount = record.getAmount();
            itemName = record.getOutputType();
            recordTime = record.getRecordTime();
            remark = record.getRemark();
        }

        if (patientId == null) {
            throw new BusinessException("这条记录缺少患者信息");
        }

        // 患者只能对「自己床位」的记录提请求，避免家属点到别人
        checkPatientOwner(patientId, "只能对自己床位的情况反馈");

        // 同一条记录已有待处理请求时不重复插入
        Long exists = correctionRequestMapper.selectCount(new LambdaQueryWrapper<RecordCorrectionRequest>()
                .eq(RecordCorrectionRequest::getRecordId, dto.getRecordId())
                .eq(RecordCorrectionRequest::getCategory, dto.getCategory())
                .eq(RecordCorrectionRequest::getStatus, "PENDING"));
        if (exists != null && exists > 0) {
            return;
        }

        RecordCorrectionRequest entity = new RecordCorrectionRequest();
        entity.setRecordId(dto.getRecordId());
        entity.setCategory(dto.getCategory());
        entity.setPatientId(patientId);
        entity.setAmount(amount);
        entity.setItemName(itemName);
        entity.setRecordTime(recordTime);
        entity.setRemark(remark == null ? "" : remark);
        entity.setReason(dto.getReason() == null ? "" : dto.getReason());
        entity.setRequesterId(UserContext.getUserId());
        entity.setRequesterRole(UserContext.getRole());
        entity.setStatus("PENDING");
        entity.setCreateTime(LocalDateTime.now());
        correctionRequestMapper.insert(entity);

        log.info("患者提交记错反馈: recordId={}, category={}, patientId={}, reason={}",
                dto.getRecordId(), dto.getCategory(), patientId, dto.getReason());
    }

    /**
     * 患者上报异常症状（血尿/黑便/水样便）→ 护士端待处理。
     *
     * 复用 record_correction_request 表，category = SYMPTOM、record_id = 0：
     * 症状可能发生在保存记录之前，没有 record_id 可挂；单开一张表只是多一次建表运维。
     * record_id = 0 不会被流水的状态回传查询命中（那里按真实 record_id 拼 IN）。
     */
    public void reportSymptom(SymptomAlertDTO dto) {
        checkPatientOwner(dto.getPatientId(), "只能对自己床位的情况反馈");

        // 同一患者同一条症状还挂着就不重复插，避免患者连点把护士的列表刷满
        Long exists = correctionRequestMapper.selectCount(new LambdaQueryWrapper<RecordCorrectionRequest>()
                .eq(RecordCorrectionRequest::getPatientId, dto.getPatientId())
                .eq(RecordCorrectionRequest::getCategory, "SYMPTOM")
                .eq(RecordCorrectionRequest::getStatus, "PENDING")
                .eq(RecordCorrectionRequest::getItemName, dto.getSymptom()));
        if (exists != null && exists > 0) {
            return;
        }

        LocalDateTime now = LocalDateTime.now();
        RecordCorrectionRequest entity = new RecordCorrectionRequest();
        entity.setRecordId(0L);
        entity.setCategory("SYMPTOM");
        entity.setPatientId(dto.getPatientId());
        entity.setAmount(dto.getAmount());
        entity.setItemName(dto.getSymptom());
        entity.setRecordTime(now);
        entity.setRemark(dto.getRemark());
        entity.setReason((dto.getCategory() == null ? "OUTPUT" : dto.getCategory()) + "|" + dto.getSymptom());
        entity.setRequesterId(UserContext.getUserId());
        entity.setRequesterRole(UserContext.getRole());
        entity.setStatus("PENDING");
        entity.setCreateTime(now);
        correctionRequestMapper.insert(entity);

        log.warn("患者上报异常症状: patientId={}, symptom={}", dto.getPatientId(), dto.getSymptom());
    }

    /**
     * 患者只能对自己的床位操作，避免家属点到别人的床
     */
    private void checkPatientOwner(Long patientId, String errorMsg) {
        if (!"PATIENT".equals(UserContext.getRole())) {
            return;
        }
        Patient patient = patientMapper.selectById(patientId);
        Long boundUserId = patient == null ? null : patient.getBoundUserId();
        if (boundUserId == null || !boundUserId.equals(UserContext.getUserId())) {
            throw new BusinessException(403, errorMsg);
        }
    }

    /**
     * 待核对列表（护士端）
     */
    public List<CorrectionRequestVO> listPending(Long wardId, String status) {
        return correctionRequestMapper.selectPendingList(wardId, status);
    }

    /**
     * 护士驳回：这条数据不可信，不留在今天的出入量里，退回给患者重新记。
     * 护士只做「对不对」的判断，不做代改——谁录的谁负责，这条线不能断。
     */
    @Transactional(rollbackFor = Exception.class)
    public void reject(Long id) {
        RecordCorrectionRequest req = correctionRequestMapper.selectById(id);
        if (req == null) {
            throw new BusinessException("这条反馈不存在");
        }
        if (!"PENDING".equals(req.getStatus())) {
            throw new BusinessException("这条反馈已经处理过了");
        }
        Long recordId = req.getRecordId();
        String category = req.getCategory();

        // 必须先改成 REJECTED 再删记录：删除会自动把 PENDING 收口成 HANDLED，顺序反了状态就错了
        correctionRequestMapper.update(null, new LambdaUpdateWrapper<RecordCorrectionRequest>()
                .set(RecordCorrectionRequest::getStatus, "REJECTED")
                .set(RecordCorrectionRequest::getHandlerId, UserContext.getUserId())
                .set(RecordCorrectionRequest::getHandleTime, LocalDateTime.now())
                .eq(RecordCorrectionRequest::getId, id));

        String reason = "护士驳回：患者反馈记错，待重新记录（反馈单号 " + id + "）";
        if ("INTAKE".equals(category)) {
            recordAuditService.logIntakeDelete(recordId, reason);
            fluidRecordService.deleteIntakeRecord(recordId);
        } else {
            recordAuditService.logOutputDelete(recordId, reason);
            fluidRecordService.deleteOutputRecord(recordId);
        }
        log.info("护士驳回记错反馈: id={}, recordId={}, category={}", id, recordId, category);
    }

    /**
     * 患者端：被护士退回、还没重记的条目
     */
    public List<CorrectionRequestVO> listMyRejected() {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            return Collections.emptyList();
        }
        List<Patient> patients = patientMapper.selectList(new LambdaQueryWrapper<Patient>()
                .select(Patient::getId)
                .eq(Patient::getBoundUserId, userId));
        if (patients.isEmpty()) {
            return Collections.emptyList();
        }
        List<Long> patientIds = patients.stream()
                .map(Patient::getId)
                .collect(Collectors.toList());
        return correctionRequestMapper.selectRejectedByPatientIds(patientIds);
    }

    /**
     * 患者按驳回要求重新记完后，把这条从「待重记」里去掉
     */
    public void markReRecorded(Long id) {
        RecordCorrectionRequest req = correctionRequestMapper.selectById(id);
        if (req == null) {
            throw new BusinessException("这条反馈不存在");
        }
        checkPatientOwner(req.getPatientId(), "只能处理自己床位的记录");

        correctionRequestMapper.update(null, new LambdaUpdateWrapper<RecordCorrectionRequest>()
                .set(RecordCorrectionRequest::getStatus, "RECORDED")
                .set(RecordCorrectionRequest::getHandleTime, LocalDateTime.now())
                .eq(RecordCorrectionRequest::getId, id)
                .eq(RecordCorrectionRequest::getStatus, "REJECTED"));
    }

    /**
     * 护士处理完（改了或确认无误）后标记已处理
     */
    public void markHandled(Long id) {
        correctionRequestMapper.update(null, new LambdaUpdateWrapper<RecordCorrectionRequest>()
                .set(RecordCorrectionRequest::getStatus, "HANDLED")
                .set(RecordCorrectionRequest::getHandlerId, UserContext.getUserId())
                .set(RecordCorrectionRequest::getHandleTime, LocalDateTime.now())
                .eq(RecordCorrectionRequest::getId, id));
    }
}
