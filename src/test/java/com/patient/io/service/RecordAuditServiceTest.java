package com.patient.io.service;

import com.patient.io.common.UserContext;
import com.patient.io.entity.IntakeRecord;
import com.patient.io.entity.OutputRecord;
import com.patient.io.entity.RecordDeleteLog;
import com.patient.io.mapper.IntakeRecordMapper;
import com.patient.io.mapper.OutputRecordMapper;
import com.patient.io.mapper.RecordDeleteLogMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class RecordAuditServiceTest {

    @Mock
    private IntakeRecordMapper intakeRecordMapper;

    @Mock
    private OutputRecordMapper outputRecordMapper;

    @Mock
    private RecordDeleteLogMapper recordDeleteLogMapper;

    @InjectMocks
    private RecordAuditService recordAuditService;

    @BeforeEach
    void setUp() {
        UserContext.set(new UserContext.CurrentUserInfo(10L, "nurse-open-id", "NURSE"));
    }

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    @Test
    void logIntakeDelete_insertsAuditLogWithRecordFields() {
        LocalDateTime recordTime = LocalDateTime.of(2026, 11, 30, 8, 30);
        IntakeRecord intake = new IntakeRecord();
        intake.setId(101L);
        intake.setPatientId(202L);
        intake.setAmount(new BigDecimal("250.00"));
        intake.setItemName("温水");
        intake.setRecordTime(recordTime);

        when(intakeRecordMapper.selectById(101L)).thenReturn(intake);

        recordAuditService.logIntakeDelete(101L, "患者反馈记错");

        ArgumentCaptor<RecordDeleteLog> captor = ArgumentCaptor.forClass(RecordDeleteLog.class);
        verify(recordDeleteLogMapper).insert(captor.capture());

        RecordDeleteLog saved = captor.getValue();
        assertEquals("INTAKE", saved.getCategory());
        assertEquals(101L, saved.getRecordId());
        assertEquals(202L, saved.getPatientId());
        assertEquals(new BigDecimal("250.00"), saved.getAmount());
        assertEquals("温水", saved.getItemName());
        assertEquals(recordTime, saved.getRecordTime());
        assertEquals("患者反馈记错", saved.getReason());
        assertEquals(10L, saved.getOperatorId());
        assertEquals("NURSE", saved.getOperatorRole());
        assertNotNull(saved.getCreateTime());
    }

    @Test
    void logOutputDelete_insertsAuditLogAndNormalizesNullReason() {
        LocalDateTime recordTime = LocalDateTime.of(2026, 11, 30, 9, 15);
        OutputRecord output = new OutputRecord();
        output.setId(301L);
        output.setPatientId(202L);
        output.setAmount(new BigDecimal("180.50"));
        output.setOutputType("URINE");
        output.setRecordTime(recordTime);

        when(outputRecordMapper.selectById(301L)).thenReturn(output);

        recordAuditService.logOutputDelete(301L, null);

        ArgumentCaptor<RecordDeleteLog> captor = ArgumentCaptor.forClass(RecordDeleteLog.class);
        verify(recordDeleteLogMapper).insert(captor.capture());

        RecordDeleteLog saved = captor.getValue();
        assertEquals("OUTPUT", saved.getCategory());
        assertEquals(301L, saved.getRecordId());
        assertEquals("URINE", saved.getItemName());
        assertEquals("", saved.getReason());
    }

    @Test
    void logIntakeDelete_doesNothingWhenRecordMissing() {
        when(intakeRecordMapper.selectById(999L)).thenReturn(null);

        recordAuditService.logIntakeDelete(999L, "撤销");

        verify(recordDeleteLogMapper, never()).insert(any());
    }

    @Test
    void logOutputDelete_swallowsExceptionToAvoidBreakingBusinessFlow() {
        when(outputRecordMapper.selectById(500L)).thenThrow(new RuntimeException("DB timeout"));

        assertDoesNotThrow(() -> recordAuditService.logOutputDelete(500L, "撤销"));
        verify(recordDeleteLogMapper, never()).insert(any());
    }
}
