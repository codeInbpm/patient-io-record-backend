package com.patient.io.service;

import com.patient.io.common.UserContext;
import com.patient.io.entity.IntakeRecord;
import com.patient.io.entity.OutputRecord;
import com.patient.io.entity.RecordDeleteLog;
import com.patient.io.mapper.IntakeRecordMapper;
import com.patient.io.mapper.OutputRecordMapper;
import com.patient.io.mapper.RecordDeleteLogMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 出入量记录删除留痕
 * 临床数据被谁删了、删了什么、为什么删，必须可追溯
 */
@Slf4j
@Service
public class RecordAuditService {

    @Autowired
    private IntakeRecordMapper intakeRecordMapper;

    @Autowired
    private OutputRecordMapper outputRecordMapper;

    @Autowired
    private RecordDeleteLogMapper recordDeleteLogMapper;

    public void logIntakeDelete(Long recordId, String reason) {
        try {
            IntakeRecord record = intakeRecordMapper.selectById(recordId);
            if (record != null) {
                insert("INTAKE", recordId, record.getPatientId(), record.getAmount(),
                        record.getItemName(), record.getRecordTime(), reason);
            }
        } catch (Exception e) {
            log.warn("记录入量删除留痕失败: {}", e.getMessage());
        }
    }

    public void logOutputDelete(Long recordId, String reason) {
        try {
            OutputRecord record = outputRecordMapper.selectById(recordId);
            if (record != null) {
                insert("OUTPUT", recordId, record.getPatientId(), record.getAmount(),
                        record.getOutputType(), record.getRecordTime(), reason);
            }
        } catch (Exception e) {
            log.warn("记录出量删除留痕失败: {}", e.getMessage());
        }
    }

    public void logIntakeEdit(IntakeRecord before, IntakeRecord after, String reason) {
        try {
            if (before == null || after == null) return;
            String detail = String.format("[修订] %s %sml -> %s %sml%s",
                    before.getItemName(), before.getAmount(),
                    after.getItemName(), after.getAmount(),
                    (reason != null && !reason.trim().isEmpty()) ? (" | 原因: " + reason.trim()) : "");
            insert("INTAKE", before.getId(), before.getPatientId(), after.getAmount(),
                    after.getItemName(), after.getRecordTime(), detail);
        } catch (Exception e) {
            log.warn("记录入量修订留痕失败: {}", e.getMessage());
        }
    }

    public void logOutputEdit(OutputRecord before, OutputRecord after, String reason) {
        try {
            if (before == null || after == null) return;
            String detail = String.format("[修订] %s %sml(%s) -> %s %sml(%s)%s",
                    before.getOutputType(), before.getAmount(), before.getNatureOrColor() == null ? "" : before.getNatureOrColor(),
                    after.getOutputType(), after.getAmount(), after.getNatureOrColor() == null ? "" : after.getNatureOrColor(),
                    (reason != null && !reason.trim().isEmpty()) ? (" | 原因: " + reason.trim()) : "");
            insert("OUTPUT", before.getId(), before.getPatientId(), after.getAmount(),
                    after.getOutputType(), after.getRecordTime(), detail);
        } catch (Exception e) {
            log.warn("记录出量修订留痕失败: {}", e.getMessage());
        }
    }

    private void insert(String category, Long recordId, Long patientId, BigDecimal amount,
                        String itemName, LocalDateTime recordTime, String reason) {
        RecordDeleteLog logEntity = new RecordDeleteLog();
        logEntity.setCategory(category);
        logEntity.setRecordId(recordId);
        logEntity.setPatientId(patientId);
        logEntity.setAmount(amount);
        logEntity.setItemName(itemName);
        logEntity.setRecordTime(recordTime);
        logEntity.setReason(reason == null ? "" : reason);
        logEntity.setOperatorId(UserContext.getUserId());
        logEntity.setOperatorRole(UserContext.getRole());
        logEntity.setCreateTime(LocalDateTime.now());
        recordDeleteLogMapper.insert(logEntity);
    }
}
