package com.patient.io.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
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
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class RecordCorrectionServiceTest {

    @Mock
    private RecordCorrectionRequestMapper correctionRequestMapper;

    @Mock
    private IntakeRecordMapper intakeRecordMapper;

    @Mock
    private OutputRecordMapper outputRecordMapper;

    @Mock
    private PatientMapper patientMapper;

    @Mock
    private FluidRecordService fluidRecordService;

    @Mock
    private RecordAuditService recordAuditService;

    @InjectMocks
    private RecordCorrectionService recordCorrectionService;

    @BeforeAll
    static void initMybatisPlusLambdaCache() {
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, Patient.class);
        TableInfoHelper.initTableInfo(assistant, RecordCorrectionRequest.class);
    }

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    @Test
    void submit_intakeSuccessForOwnPatient() {
        UserContext.set(new UserContext.CurrentUserInfo(88L, "wx-patient", "PATIENT"));

        IntakeRecord intake = new IntakeRecord();
        intake.setId(11L);
        intake.setPatientId(200L);
        intake.setAmount(new BigDecimal("300"));
        intake.setItemName("米汤");
        intake.setRecordTime(LocalDateTime.of(2026, 11, 30, 9, 0));
        intake.setRemark("半碗");
        when(intakeRecordMapper.selectById(11L)).thenReturn(intake);

        Patient patient = new Patient();
        patient.setId(200L);
        patient.setBoundUserId(88L);
        when(patientMapper.selectById(200L)).thenReturn(patient);
        when(correctionRequestMapper.selectCount(any(LambdaQueryWrapper.class))).thenReturn(0L);

        CorrectionRequestDTO dto = new CorrectionRequestDTO();
        dto.setRecordId(11L);
        dto.setCategory("INTAKE");
        dto.setReason("多写了一个0");

        recordCorrectionService.submit(dto);

        ArgumentCaptor<RecordCorrectionRequest> captor = ArgumentCaptor.forClass(RecordCorrectionRequest.class);
        verify(correctionRequestMapper).insert(captor.capture());

        RecordCorrectionRequest saved = captor.getValue();
        assertEquals(11L, saved.getRecordId());
        assertEquals("INTAKE", saved.getCategory());
        assertEquals(200L, saved.getPatientId());
        assertEquals("米汤", saved.getItemName());
        assertEquals("PENDING", saved.getStatus());
        assertEquals("多写了一个0", saved.getReason());
        assertEquals(88L, saved.getRequesterId());
        assertEquals("PATIENT", saved.getRequesterRole());
    }

    @Test
    void submit_throws403WhenPatientRequestsOtherBed() {
        UserContext.set(new UserContext.CurrentUserInfo(88L, "wx-patient", "PATIENT"));

        OutputRecord output = new OutputRecord();
        output.setId(22L);
        output.setPatientId(300L);
        when(outputRecordMapper.selectById(22L)).thenReturn(output);

        Patient otherPatient = new Patient();
        otherPatient.setId(300L);
        otherPatient.setBoundUserId(999L);
        when(patientMapper.selectById(300L)).thenReturn(otherPatient);

        CorrectionRequestDTO dto = new CorrectionRequestDTO();
        dto.setRecordId(22L);
        dto.setCategory("OUTPUT");

        BusinessException ex = assertThrows(BusinessException.class, () -> recordCorrectionService.submit(dto));
        assertEquals(403, ex.getCode());
        verify(correctionRequestMapper, never()).insert(any());
    }

    @Test
    void submit_skipsInsertWhenPendingAlreadyExists() {
        UserContext.set(new UserContext.CurrentUserInfo(10L, "nurse", "NURSE"));

        IntakeRecord intake = new IntakeRecord();
        intake.setId(11L);
        intake.setPatientId(200L);
        when(intakeRecordMapper.selectById(11L)).thenReturn(intake);
        when(correctionRequestMapper.selectCount(any(LambdaQueryWrapper.class))).thenReturn(1L);

        CorrectionRequestDTO dto = new CorrectionRequestDTO();
        dto.setRecordId(11L);
        dto.setCategory("INTAKE");

        recordCorrectionService.submit(dto);

        verify(correctionRequestMapper, never()).insert(any());
    }

    @Test
    void reportSymptom_insertsSymptomRecord() {
        UserContext.set(new UserContext.CurrentUserInfo(88L, "wx-patient", "PATIENT"));

        Patient patient = new Patient();
        patient.setId(200L);
        patient.setBoundUserId(88L);
        when(patientMapper.selectById(200L)).thenReturn(patient);
        when(correctionRequestMapper.selectCount(any(LambdaQueryWrapper.class))).thenReturn(0L);

        SymptomAlertDTO dto = new SymptomAlertDTO();
        dto.setPatientId(200L);
        dto.setSymptom("血尿");
        dto.setAmount(new BigDecimal("120"));
        dto.setRemark("淡红色");

        recordCorrectionService.reportSymptom(dto);

        ArgumentCaptor<RecordCorrectionRequest> captor = ArgumentCaptor.forClass(RecordCorrectionRequest.class);
        verify(correctionRequestMapper).insert(captor.capture());

        RecordCorrectionRequest saved = captor.getValue();
        assertEquals(0L, saved.getRecordId());
        assertEquals("SYMPTOM", saved.getCategory());
        assertEquals("血尿", saved.getItemName());
        assertEquals("OUTPUT|血尿", saved.getReason());
        assertEquals("PENDING", saved.getStatus());
    }

    @Test
    void listPending_delegatesToXmlMapperQuery() {
        CorrectionRequestVO vo = new CorrectionRequestVO();
        vo.setId(1L);
        vo.setPatientName("张三");
        vo.setBedNo("01床");
        when(correctionRequestMapper.selectPendingList(36L, "PENDING")).thenReturn(Collections.singletonList(vo));

        List<CorrectionRequestVO> result = recordCorrectionService.listPending(36L, "PENDING");

        assertEquals(1, result.size());
        assertEquals("张三", result.get(0).getPatientName());
        verify(correctionRequestMapper).selectPendingList(36L, "PENDING");
    }

    @Test
    void reject_updatesStatusBeforeAuditAndDelete() {
        UserContext.set(new UserContext.CurrentUserInfo(5L, "nurse", "NURSE"));

        RecordCorrectionRequest req = new RecordCorrectionRequest();
        req.setId(50L);
        req.setRecordId(101L);
        req.setCategory("INTAKE");
        req.setStatus("PENDING");
        when(correctionRequestMapper.selectById(50L)).thenReturn(req);

        recordCorrectionService.reject(50L);

        InOrder inOrder = inOrder(correctionRequestMapper, recordAuditService, fluidRecordService);
        inOrder.verify(correctionRequestMapper).update(isNull(), any(LambdaUpdateWrapper.class));
        inOrder.verify(recordAuditService).logIntakeDelete(eq(101L), contains("50"));
        inOrder.verify(fluidRecordService).deleteIntakeRecord(101L);
    }

    @Test
    void reject_throwsWhenAlreadyHandled() {
        RecordCorrectionRequest req = new RecordCorrectionRequest();
        req.setId(50L);
        req.setStatus("HANDLED");
        when(correctionRequestMapper.selectById(50L)).thenReturn(req);

        assertThrows(BusinessException.class, () -> recordCorrectionService.reject(50L));
        verify(fluidRecordService, never()).deleteIntakeRecord(any());
    }

    @Test
    void listMyRejected_returnsEmptyWhenNotLoggedIn() {
        UserContext.clear();
        List<CorrectionRequestVO> result = recordCorrectionService.listMyRejected();
        assertTrue(result.isEmpty());
        verifyNoInteractions(patientMapper, correctionRequestMapper);
    }

    @Test
    void listMyRejected_queriesXmlWithBoundPatientIds() {
        UserContext.set(new UserContext.CurrentUserInfo(88L, "wx-patient", "PATIENT"));

        Patient p1 = new Patient();
        p1.setId(201L);
        Patient p2 = new Patient();
        p2.setId(202L);
        when(patientMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(Arrays.asList(p1, p2));

        CorrectionRequestVO vo = new CorrectionRequestVO();
        vo.setId(7L);
        vo.setStatus("REJECTED");
        when(correctionRequestMapper.selectRejectedByPatientIds(Arrays.asList(201L, 202L)))
                .thenReturn(Collections.singletonList(vo));

        List<CorrectionRequestVO> result = recordCorrectionService.listMyRejected();

        assertEquals(1, result.size());
        assertEquals(7L, result.get(0).getId());
        verify(correctionRequestMapper).selectRejectedByPatientIds(Arrays.asList(201L, 202L));
    }

    @Test
    void markReRecorded_updatesWhenOwnerMatches() {
        UserContext.set(new UserContext.CurrentUserInfo(88L, "wx-patient", "PATIENT"));

        RecordCorrectionRequest req = new RecordCorrectionRequest();
        req.setId(60L);
        req.setPatientId(200L);
        req.setStatus("REJECTED");
        when(correctionRequestMapper.selectById(60L)).thenReturn(req);

        Patient patient = new Patient();
        patient.setId(200L);
        patient.setBoundUserId(88L);
        when(patientMapper.selectById(200L)).thenReturn(patient);

        recordCorrectionService.markReRecorded(60L);

        verify(correctionRequestMapper).update(isNull(), any(LambdaUpdateWrapper.class));
    }

    @Test
    void markReRecorded_throws403WhenOtherPatient() {
        UserContext.set(new UserContext.CurrentUserInfo(88L, "wx-patient", "PATIENT"));

        RecordCorrectionRequest req = new RecordCorrectionRequest();
        req.setId(60L);
        req.setPatientId(200L);
        when(correctionRequestMapper.selectById(60L)).thenReturn(req);

        Patient patient = new Patient();
        patient.setId(200L);
        patient.setBoundUserId(999L);
        when(patientMapper.selectById(200L)).thenReturn(patient);

        BusinessException ex = assertThrows(BusinessException.class, () -> recordCorrectionService.markReRecorded(60L));
        assertEquals(403, ex.getCode());
        verify(correctionRequestMapper, never()).update(any(), any());
    }

    @Test
    void markHandled_executesLambdaUpdate() {
        UserContext.set(new UserContext.CurrentUserInfo(5L, "nurse", "NURSE"));

        recordCorrectionService.markHandled(77L);

        verify(correctionRequestMapper).update(isNull(), any(LambdaUpdateWrapper.class));
    }
}
