package com.patient.io.service;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.patient.io.common.BusinessException;
import com.patient.io.common.TenantContext;
import com.patient.io.common.UserContext;
import com.patient.io.dto.FeedbackHandleDTO;
import com.patient.io.entity.IntakeRecord;
import com.patient.io.entity.Nurse;
import com.patient.io.entity.OutputRecord;
import com.patient.io.entity.RecordCorrectionRequest;
import com.patient.io.entity.SysAdminUser;
import com.patient.io.mapper.IntakeRecordMapper;
import com.patient.io.mapper.NurseMapper;
import com.patient.io.mapper.OutputRecordMapper;
import com.patient.io.mapper.RecordCorrectionRequestMapper;
import com.patient.io.mapper.SysAdminUserMapper;
import com.patient.io.vo.FeedbackItemVO;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 反馈处理中心。
 *
 * 护士端（小程序）与家属端上报的「记错了 / 出现异常症状 / 家属诉求」都落在
 * record_correction_request 一张表里，后台此前没有任何出口。这里统一收口：
 * 列出 → 核对 → 处置（修正 / 核对无误 / 驳回 / 转交 / 回复 / 延后）→ 回传状态。
 *
 * 唯一处理人是护士长；医院管理员与超管只读（校验放在 Controller 层）。
 */
@Slf4j
@Service
public class FeedbackCenterService {

    /** 各类型的处理时限（分钟），超时即置顶并计入时效统计 */
    private static final int SLA_SYMPTOM = 15;
    private static final int SLA_CORRECTION = 240;
    private static final int SLA_FAMILY = 120;

    @Autowired
    private RecordCorrectionRequestMapper correctionRequestMapper;

    @Autowired
    private IntakeRecordMapper intakeRecordMapper;

    @Autowired
    private OutputRecordMapper outputRecordMapper;

    @Autowired
    private SysAdminUserMapper adminUserMapper;

    @Autowired
    private NurseMapper nurseMapper;

    @Autowired
    private RbacService rbacService;

    @Autowired
    private FluidRecordService fluidRecordService;

    @Autowired
    private RecordAuditService recordAuditService;

    /**
     * 列表 + 统计。
     *
     * @param status PENDING / DONE / ALL
     */
    public Map<String, Object> list(Long wardId, String category, String status, String keyword, int page, int size) {
        Long hospitalId = TenantContext.getHospitalId();
        String normCategory = normalizeUpper(category);
        String normStatus = normalizeUpper(status);
        String normKeyword = keyword == null || keyword.trim().isEmpty() ? null : keyword.trim();

        long total = correctionRequestMapper.countFeedback(hospitalId, wardId, normCategory, normStatus, normKeyword);

        int safeSize = size <= 0 || size > 100 ? 20 : size;
        int safePage = page <= 0 ? 1 : page;
        int offset = (safePage - 1) * safeSize;

        List<FeedbackItemVO> items = correctionRequestMapper.selectFeedbackPage(
                hospitalId, wardId, normCategory, normStatus, normKeyword, offset, safeSize);
        if (items == null) {
            items = Collections.emptyList();
        }
        items.forEach(this::enrichFeedbackItem);

        // 超时优先 + 高优优先 + 等待最久的靠前
        if (!"DONE".equalsIgnoreCase(status)) {
            items.sort((a, b) -> {
                if (a.isOverdue() != b.isOverdue()) {
                    return a.isOverdue() ? -1 : 1;
                }
                int levelDiff = levelWeight(b.getLevel()) - levelWeight(a.getLevel());
                if (levelDiff != 0) {
                    return levelDiff;
                }
                return Long.compare(b.getWaitMinutes(), a.getWaitMinutes());
            });
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("items", items);
        result.put("total", (int) total);
        result.put("page", safePage);
        result.put("size", safeSize);
        result.put("summary", summary(wardId));
        return result;
    }

    public FeedbackItemVO detail(Long id) {
        FeedbackItemVO vo = correctionRequestMapper.selectFeedbackDetail(id);
        if (vo == null) {
            throw new BusinessException("这条反馈不存在或已删除");
        }
        enrichFeedbackItem(vo);
        return vo;
    }

    /**
     * 头部 KPI。pending 口径只算真正待处理的，延后未到期的仍计入待处理但不算超时。
     */
    public Map<String, Object> summary(Long wardId) {
        Long hospitalId = TenantContext.getHospitalId();
        LocalDateTime now = LocalDateTime.now();

        Map<String, Object> row = correctionRequestMapper.selectPendingSummary(
                hospitalId,
                wardId,
                now.minusMinutes(SLA_SYMPTOM),
                now.minusMinutes(SLA_FAMILY),
                now.minusMinutes(SLA_CORRECTION));
        if (row == null) {
            row = Collections.emptyMap();
        }

        Map<String, Object> done = correctionRequestMapper.selectHandledTodaySummary(
                hospitalId, wardId, LocalDate.now().atStartOfDay());
        if (done == null) {
            done = Collections.emptyMap();
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("pendingTotal", toInt(row.get("pending_total")));
        result.put("symptom", toInt(row.get("symptom")));
        result.put("correction", toInt(row.get("correction")));
        result.put("family", toInt(row.get("family")));
        result.put("overdue", toInt(row.get("overdue")));
        result.put("handledToday", toInt(done.get("handled_today")));
        Object avg = done.get("avg_minutes");
        result.put("avgHandleMinutes", avg == null ? 0 : Math.round(((Number) avg).doubleValue()));
        return result;
    }

    /**
     * 处置一条反馈。
     */
    @Transactional(rollbackFor = Exception.class)
    public void handle(Long id, FeedbackHandleDTO dto) {
        RecordCorrectionRequest req = correctionRequestMapper.selectById(id);
        if (req == null) {
            throw new BusinessException("这条反馈不存在或已删除");
        }
        if (!"PENDING".equals(req.getStatus())) {
            throw new BusinessException("这条反馈已经处理过了，不能重复处理");
        }

        String action = dto.getAction() == null ? "" : dto.getAction().trim().toUpperCase();
        String category = req.getCategory() == null ? "" : req.getCategory();
        boolean recordCategory = "INTAKE".equals(category) || "OUTPUT".equals(category);

        if (!recordCategory && ("FIX".equals(action) || "REJECT".equals(action))) {
            throw new BusinessException("症状与家属反馈不涉及数值修正，请选择「已处置 / 转交 / 回复」");
        }
        if (!recordCategory && "CONFIRM".equals(action)) {
            throw new BusinessException("家属反馈没有可核对的原记录，请选择「回复 / 转交」");
        }

        Long recordId = req.getRecordId();
        Long patientId = req.getPatientId();
        String note = dto.getNote() == null ? "" : dto.getNote().trim();
        String handlerName = currentHandlerName();
        Long handlerId = UserContext.getUserId();
        LocalDateTime now = LocalDateTime.now();

        if ("FIX".equals(action)) {
            // FIX 会直接改写原记录，属高危操作：除 feedback:handle 外还需要 feedback:fix
            if (!rbacService.hasPermission("feedback:fix")) {
                throw new BusinessException(403, "无权限直接修正原记录，请改用「核对无误 / 转交 / 回复」");
            }
            applyFix(id, req, dto, note, handlerName, handlerId, now);
            return;
        }

        if ("REJECT".equals(action)) {
            if (recordId == null || recordId == 0) {
                throw new BusinessException("这条反馈没有关联记录，无法驳回");
            }
            if (note.isEmpty()) {
                throw new BusinessException("驳回必须填写原因，否则家属端不知道哪里记错了");
            }
            // 先改状态再删记录：删除会把同记录的 PENDING 收口，顺序反了状态就错
            correctionRequestMapper.update(null, new LambdaUpdateWrapper<RecordCorrectionRequest>()
                    .set(RecordCorrectionRequest::getStatus, "REJECTED")
                    .set(RecordCorrectionRequest::getHandleAction, "REJECT")
                    .set(RecordCorrectionRequest::getHandleNote, note)
                    .set(RecordCorrectionRequest::getHandlerId, handlerId)
                    .set(RecordCorrectionRequest::getHandlerName, handlerName)
                    .set(RecordCorrectionRequest::getHandleTime, now)
                    .set(RecordCorrectionRequest::getSyncStatus, "SYNCED")
                    .eq(RecordCorrectionRequest::getId, id)
                    .eq(RecordCorrectionRequest::getStatus, "PENDING"));

            String reason = "护士长驳回：患者反馈记错，待重新记录（反馈单 " + id + "）";
            if ("INTAKE".equals(category)) {
                recordAuditService.logIntakeDelete(recordId, reason);
                fluidRecordService.deleteIntakeRecord(recordId);
            } else {
                recordAuditService.logOutputDelete(recordId, reason);
                fluidRecordService.deleteOutputRecord(recordId);
            }
            log.info("护士长驳回反馈: id={}, recordId={}, category={}", id, recordId, category);
            return;
        }

        if ("DEFER".equals(action)) {
            int minutes = dto.getDeferMinutes() == null || dto.getDeferMinutes() <= 0 ? 30 : dto.getDeferMinutes();
            correctionRequestMapper.update(null, new LambdaUpdateWrapper<RecordCorrectionRequest>()
                    .set(RecordCorrectionRequest::getHandleAction, "DEFER")
                    .set(RecordCorrectionRequest::getHandleNote, note)
                    .set(RecordCorrectionRequest::getHandlerId, handlerId)
                    .set(RecordCorrectionRequest::getHandlerName, handlerName)
                    .set(RecordCorrectionRequest::getDeferUntil, now.plusMinutes(minutes))
                    .eq(RecordCorrectionRequest::getId, id)
                    .eq(RecordCorrectionRequest::getStatus, "PENDING"));
            return;
        }

        if ("REFER".equals(action) || "REPLY".equals(action)) {
            if (note.isEmpty()) {
                throw new BusinessException("REFER".equals(action) ? "转交医生需填写转交意见" : "回复家属需填写回复内容");
            }
        }

        if (!"CONFIRM".equals(action) && !"REFER".equals(action) && !"REPLY".equals(action)) {
            throw new BusinessException("不支持的处理方式：" + action);
        }

        correctionRequestMapper.update(null, new LambdaUpdateWrapper<RecordCorrectionRequest>()
                .set(RecordCorrectionRequest::getStatus, "HANDLED")
                .set(RecordCorrectionRequest::getHandleAction, action)
                .set(RecordCorrectionRequest::getHandleNote, note)
                .set(RecordCorrectionRequest::getHandlerId, handlerId)
                .set(RecordCorrectionRequest::getHandlerName, handlerName)
                .set(RecordCorrectionRequest::getHandleTime, now)
                .set(RecordCorrectionRequest::getSyncStatus, "SYNCED")
                .eq(RecordCorrectionRequest::getId, id)
                .eq(RecordCorrectionRequest::getStatus, "PENDING"));

        if (patientId != null) {
            log.info("护士长处理反馈: id={}, action={}, patientId={}", id, action, patientId);
        }
    }

    /**
     * 通过并修正数值：改记录 → 重算日汇总 → 反馈单留痕（修正前后值都在单子上）
     */
    private void applyFix(Long id, RecordCorrectionRequest req, FeedbackHandleDTO dto, String note,
                          String handlerName, Long handlerId, LocalDateTime now) {
        if (dto.getCorrectedAmount() == null) {
            throw new BusinessException("请填写修正后数值");
        }
        BigDecimal corrected = dto.getCorrectedAmount();
        if (corrected.compareTo(BigDecimal.ZERO) < 0) {
            throw new BusinessException("修正后数值不能为负数");
        }
        if (corrected.compareTo(new BigDecimal("20000")) > 0) {
            throw new BusinessException("修正后数值超出合理范围（0 ~ 20000），请确认单位是否为 ml");
        }

        Long recordId = req.getRecordId();
        String category = req.getCategory();
        if (recordId == null || recordId == 0) {
            throw new BusinessException("这条反馈没有关联记录，无法修正，请选择驳回");
        }

        BigDecimal oldAmount;
        LocalDate recordDate;
        if ("INTAKE".equals(category)) {
            IntakeRecord record = intakeRecordMapper.selectById(recordId);
            if (record == null) {
                throw new BusinessException("原记录已被删除，无法修正，请选择驳回");
            }
            oldAmount = record.getAmount() == null ? BigDecimal.ZERO : record.getAmount();
            recordDate = record.getRecordDate();
            String appendRemark = buildFixRemark(id, oldAmount, corrected);
            record.setAmount(corrected);
            record.setRemark((record.getRemark() == null ? "" : record.getRemark()) + appendRemark);
            intakeRecordMapper.updateById(record);
        } else {
            OutputRecord record = outputRecordMapper.selectById(recordId);
            if (record == null) {
                throw new BusinessException("原记录已被删除，无法修正，请选择驳回");
            }
            oldAmount = record.getAmount() == null ? BigDecimal.ZERO : record.getAmount();
            recordDate = record.getRecordDate();
            String appendRemark = buildFixRemark(id, oldAmount, corrected);
            record.setAmount(corrected);
            record.setRemark((record.getRemark() == null ? "" : record.getRemark()) + appendRemark);
            outputRecordMapper.updateById(record);
        }

        if (recordDate != null) {
            fluidRecordService.refreshDailySummary(req.getPatientId(), recordDate);
        }

        correctionRequestMapper.update(null, new LambdaUpdateWrapper<RecordCorrectionRequest>()
                .set(RecordCorrectionRequest::getStatus, "HANDLED")
                .set(RecordCorrectionRequest::getHandleAction, "FIX")
                .set(RecordCorrectionRequest::getHandleNote, note)
                .set(RecordCorrectionRequest::getHandlerId, handlerId)
                .set(RecordCorrectionRequest::getHandlerName, handlerName)
                .set(RecordCorrectionRequest::getCorrectedAmount, corrected)
                .set(RecordCorrectionRequest::getHandleTime, now)
                .set(RecordCorrectionRequest::getSyncStatus, "SYNCED")
                .eq(RecordCorrectionRequest::getId, id)
                .eq(RecordCorrectionRequest::getStatus, "PENDING"));

        log.info("护士长修正记录: feedbackId={}, recordId={}, {} -> {}", id, recordId, oldAmount, corrected);
    }

    private String buildFixRemark(Long id, BigDecimal oldAmount, BigDecimal corrected) {
        return "（护士长修正：原 " + oldAmount.stripTrailingZeros().toPlainString()
                + " → " + corrected.stripTrailingZeros().toPlainString() + "，反馈单 " + id + "）";
    }

    /** 当前操作人姓名：管理员取 sys_admin_user，护士长取 nurse */
    private String currentHandlerName() {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            return "系统";
        }
        String role = UserContext.getRole();
        try {
            if ("SUPER_ADMIN".equals(role) || "HOSPITAL_ADMIN".equals(role)) {
                SysAdminUser admin = adminUserMapper.selectById(userId);
                return admin == null || admin.getRealName() == null ? "管理员" : admin.getRealName();
            }
            Nurse nurse = nurseMapper.selectById(userId);
            return nurse == null || nurse.getRealName() == null ? "护士长" : nurse.getRealName();
        } catch (Exception e) {
            return "操作人#" + userId;
        }
    }

    private void enrichFeedbackItem(FeedbackItemVO vo) {
        String category = vo.getCategory();
        vo.setRecordCategory(category);
        if ("SYMPTOM".equals(category)) {
            vo.setTypeLabel("症状上报");
        } else if ("FAMILY".equals(category)) {
            vo.setTypeLabel("家属反馈");
        } else {
            vo.setTypeLabel("数据更正");
        }

        String level = vo.getLevel();
        vo.setLevelLabel("HIGH".equals(level) ? "高" : ("LOW".equals(level) ? "低" : "中"));
        vo.setSourceLabel("FAMILY".equals(vo.getSource()) ? "家属反馈" : "小程序上报");

        LocalDateTime now = LocalDateTime.now();
        if (vo.getCreateTime() != null) {
            vo.setWaitMinutes(Math.max(0, Duration.between(vo.getCreateTime(), now).toMinutes()));
            if ("PENDING".equals(vo.getStatus())) {
                int sla = slaMinutes(category);
                boolean deferred = vo.getDeferUntil() != null && vo.getDeferUntil().isAfter(now);
                if (!deferred && vo.getWaitMinutes() > sla) {
                    vo.setOverdue(true);
                    vo.setOverdueMinutes(vo.getWaitMinutes() - sla);
                }
            }
        }
        if (vo.getCreateTime() != null && vo.getHandleTime() != null) {
            vo.setHandleMinutes(Math.max(0, Duration.between(vo.getCreateTime(), vo.getHandleTime()).toMinutes()));
        }
        if (vo.getCreateTime() != null && vo.getId() != null) {
            vo.setCode("FK-" + vo.getCreateTime().format(DateTimeFormatter.ofPattern("yyyyMMdd")) + "-"
                    + String.format("%04d", vo.getId() % 10000));
        }
    }

    private static String normalizeUpper(String s) {
        return s == null || s.trim().isEmpty() ? null : s.trim().toUpperCase();
    }

    private static int levelWeight(String level) {
        if ("HIGH".equalsIgnoreCase(level)) return 3;
        if ("LOW".equalsIgnoreCase(level)) return 1;
        return 2;
    }

    private static int slaMinutes(String category) {
        if ("SYMPTOM".equals(category)) return SLA_SYMPTOM;
        if ("FAMILY".equals(category)) return SLA_FAMILY;
        return SLA_CORRECTION;
    }

    private static int toInt(Object o) {
        if (o == null) return 0;
        return ((Number) o).intValue();
    }

    /** 供运维/测试使用：把历史反馈补上病区冗余，跨病区筛选才不会漏 */
    public int backfillWard() {
        return correctionRequestMapper.backfillWard();
    }
}
