package com.patient.io.service;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.patient.io.common.BusinessException;
import com.patient.io.common.UserContext;
import com.patient.io.dto.FeedbackHandleDTO;
import com.patient.io.entity.IntakeRecord;
import com.patient.io.entity.Nurse;
import com.patient.io.entity.RecordCorrectionRequest;
import com.patient.io.mapper.IntakeRecordMapper;
import com.patient.io.mapper.NurseMapper;
import com.patient.io.mapper.OutputRecordMapper;
import com.patient.io.mapper.RecordCorrectionRequestMapper;
import com.patient.io.mapper.SysAdminUserMapper;
import com.patient.io.vo.FeedbackItemVO;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class FeedbackCenterServiceTest {

    @Mock private RecordCorrectionRequestMapper correctionRequestMapper;
    @Mock private IntakeRecordMapper intakeRecordMapper;
    @Mock private OutputRecordMapper outputRecordMapper;
    @Mock private SysAdminUserMapper adminUserMapper;
    @Mock private NurseMapper nurseMapper;
    @Mock private RbacService rbacService;
    @Mock private FluidRecordService fluidRecordService;
    @Mock private RecordAuditService recordAuditService;

    @InjectMocks
    private FeedbackCenterService service;

    @BeforeEach
    void setUp() {
        UserContext.set(new UserContext.CurrentUserInfo(1L, "hn", "HEAD_NURSE"));
    }

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    @Test
    @SuppressWarnings("unchecked")
    void list_sortsOverdueAndHighPriorityFirst() {
        FeedbackItemVO normal = new FeedbackItemVO();
        normal.setId(1L);
        normal.setCategory("INTAKE");
        normal.setLevel("LOW");
        normal.setStatus("PENDING");
        normal.setCreateTime(LocalDateTime.now().minusMinutes(5));

        FeedbackItemVO overdueSymptom = new FeedbackItemVO();
        overdueSymptom.setId(2L);
        overdueSymptom.setCategory("SYMPTOM");
        overdueSymptom.setLevel("HIGH");
        overdueSymptom.setStatus("PENDING");
        overdueSymptom.setCreateTime(LocalDateTime.now().minusMinutes(30));

        when(correctionRequestMapper.countFeedback(any(), any(), any(), any(), any())).thenReturn(2L);
        when(correctionRequestMapper.selectFeedbackPage(any(), any(), any(), any(), any(), eq(0), eq(20)))
                .thenReturn(Arrays.asList(normal, overdueSymptom));
        when(correctionRequestMapper.selectPendingSummary(any(), any(), any(), any(), any())).thenReturn(new HashMap<>());
        when(correctionRequestMapper.selectHandledTodaySummary(any(), any(), any())).thenReturn(new HashMap<>());

        Map<String, Object> res = service.list(36L, "ALL", "PENDING", null, 1, 20);
        List<FeedbackItemVO> items = (List<FeedbackItemVO>) res.get("items");
        assertEquals(2L, items.get(0).getId());
        assertTrue(items.get(0).isOverdue());
        assertEquals("症状上报", items.get(0).getTypeLabel());
    }

    @Test
    void handle_fixUpdatesOriginalIntakeAndRefreshesDailySummary() {
        RecordCorrectionRequest req = new RecordCorrectionRequest();
        req.setId(10L);
        req.setRecordId(55L);
        req.setPatientId(200L);
        req.setCategory("INTAKE");
        req.setStatus("PENDING");
        when(correctionRequestMapper.selectById(10L)).thenReturn(req);

        Nurse hn = new Nurse();
        hn.setId(1L);
        hn.setRealName("张洁护士长");
        when(nurseMapper.selectById(1L)).thenReturn(hn);
        when(rbacService.hasPermission("feedback:fix")).thenReturn(true);

        IntakeRecord intake = new IntakeRecord();
        intake.setId(55L);
        intake.setAmount(new BigDecimal("1000"));
        intake.setRecordDate(LocalDate.of(2026, 11, 30));
        intake.setRemark("原备注");
        when(intakeRecordMapper.selectById(55L)).thenReturn(intake);

        FeedbackHandleDTO dto = new FeedbackHandleDTO();
        dto.setAction("FIX");
        dto.setCorrectedAmount(new BigDecimal("100"));
        dto.setNote("核实为100ml");

        service.handle(10L, dto);

        assertEquals(new BigDecimal("100"), intake.getAmount());
        assertTrue(intake.getRemark().contains("1000 → 100"));
        verify(intakeRecordMapper).updateById(intake);
        verify(fluidRecordService).refreshDailySummary(200L, LocalDate.of(2026, 11, 30));
        verify(correctionRequestMapper).update(isNull(), any(LambdaUpdateWrapper.class));
    }

    @Test
    void handle_fixThrows403WithoutPermission() {
        RecordCorrectionRequest req = new RecordCorrectionRequest();
        req.setId(10L);
        req.setCategory("INTAKE");
        req.setStatus("PENDING");
        when(correctionRequestMapper.selectById(10L)).thenReturn(req);
        when(rbacService.hasPermission("feedback:fix")).thenReturn(false);

        FeedbackHandleDTO dto = new FeedbackHandleDTO();
        dto.setAction("FIX");

        BusinessException ex = assertThrows(BusinessException.class, () -> service.handle(10L, dto));
        assertEquals(403, ex.getCode());
    }

    @Test
    void handle_rejectUpdatesStatusBeforeAuditAndDelete() {
        RecordCorrectionRequest req = new RecordCorrectionRequest();
        req.setId(11L);
        req.setRecordId(66L);
        req.setPatientId(200L);
        req.setCategory("OUTPUT");
        req.setStatus("PENDING");
        when(correctionRequestMapper.selectById(11L)).thenReturn(req);

        FeedbackHandleDTO dto = new FeedbackHandleDTO();
        dto.setAction("REJECT");
        dto.setNote("量不对请重记");

        service.handle(11L, dto);

        InOrder inOrder = inOrder(correctionRequestMapper, recordAuditService, fluidRecordService);
        inOrder.verify(correctionRequestMapper).update(isNull(), any(LambdaUpdateWrapper.class));
        inOrder.verify(recordAuditService).logOutputDelete(eq(66L), contains("11"));
        inOrder.verify(fluidRecordService).deleteOutputRecord(66L);
    }

    @Test
    void backfillWard_delegatesToXmlMapper() {
        when(correctionRequestMapper.backfillWard()).thenReturn(5);
        assertEquals(5, service.backfillWard());
    }
}
