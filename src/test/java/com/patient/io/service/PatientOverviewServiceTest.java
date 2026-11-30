package com.patient.io.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.patient.io.common.BusinessException;
import com.patient.io.common.TenantContext;
import com.patient.io.entity.DailySummary;
import com.patient.io.entity.InfusionRecord;
import com.patient.io.entity.ShiftHandover;
import com.patient.io.mapper.DailySummaryMapper;
import com.patient.io.mapper.InfusionRecordMapper;
import com.patient.io.mapper.IntakeRecordMapper;
import com.patient.io.mapper.OutputRecordMapper;
import com.patient.io.mapper.PatientOverviewMapper;
import com.patient.io.mapper.RecordCorrectionRequestMapper;
import com.patient.io.mapper.ShiftHandoverMapper;
import com.patient.io.vo.PatientWithWardVO;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class PatientOverviewServiceTest {

    @Mock private PatientOverviewMapper patientOverviewMapper;
    @Mock private DailySummaryMapper dailySummaryMapper;
    @Mock private InfusionRecordMapper infusionRecordMapper;
    @Mock private ShiftHandoverMapper shiftHandoverMapper;
    @Mock private RecordCorrectionRequestMapper recordCorrectionRequestMapper;
    @Mock private IntakeRecordMapper intakeRecordMapper;
    @Mock private OutputRecordMapper outputRecordMapper;

    @InjectMocks
    private PatientOverviewService service;

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    @Test
    @SuppressWarnings("unchecked")
    void overview_aggregatesAllSectionsCleanly() {
        TenantContext.setHospitalId(1L);

        PatientWithWardVO p = new PatientWithWardVO();
        p.setId(100L);
        p.setHospitalId(1L);
        p.setPatientName("张三");
        p.setBedNo("01床");
        p.setWardId(36L);
        p.setWardName("消化内科三病区");
        p.setGender(1);
        p.setStatus(1);
        p.setAdmissionDate(LocalDate.of(2026, 11, 25));
        when(patientOverviewMapper.selectPatientWithWard(100L)).thenReturn(p);
        when(patientOverviewMapper.selectResponsibleNurseNames(100L)).thenReturn(Collections.singletonList("李护士"));

        DailySummary ds = new DailySummary();
        ds.setRecordDate(LocalDate.of(2026, 11, 30));
        ds.setTotalIntake(new BigDecimal("1500"));
        ds.setTotalOutput(new BigDecimal("1200"));
        ds.setNetBalance(new BigDecimal("300"));
        ds.setUrineOutput(new BigDecimal("1000"));
        ds.setIsAbnormal(0);
        when(dailySummaryMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(Collections.singletonList(ds));

        InfusionRecord inf = new InfusionRecord();
        inf.setId(5L);
        inf.setCapacity(500);
        inf.setUsageType("IV");
        inf.setStartTime(LocalDateTime.now().minusMinutes(30));
        inf.setEstimatedEndTime(LocalDateTime.now().plusMinutes(60));
        inf.setNurseName("李护士");
        when(infusionRecordMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(Collections.singletonList(inf));

        ShiftHandover sh = new ShiftHandover();
        sh.setId(9L);
        sh.setShiftDate(LocalDate.of(2026, 11, 30));
        sh.setShiftType("NIGHT");
        sh.setStatus("SUBMITTED");
        sh.setMemo("重点观察引流液颜色");
        when(shiftHandoverMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(Collections.singletonList(sh));

        when(recordCorrectionRequestMapper.selectCount(any(LambdaQueryWrapper.class))).thenReturn(2L);
        when(intakeRecordMapper.selectCount(any(LambdaQueryWrapper.class))).thenReturn(4L);
        when(outputRecordMapper.selectCount(any(LambdaQueryWrapper.class))).thenReturn(3L);

        Map<String, Object> res = service.overview(100L);

        assertEquals(true, res.get("assigned"));
        assertEquals(2, res.get("pendingFeedback"));
        Map<String, Object> patient = (Map<String, Object>) res.get("patient");
        assertEquals("张三", patient.get("patientName"));
        assertEquals("消化内科三病区", patient.get("wardName"));
        Map<String, Object> recordCount = (Map<String, Object>) res.get("recordCount");
        assertEquals(4, recordCount.get("intake"));
        assertEquals(3, recordCount.get("output"));
        assertEquals(1, ((List<?>) res.get("infusions")).size());
        assertEquals(1, ((List<?>) res.get("handovers")).size());
    }

    @Test
    void overview_throws403ForCrossHospitalPatient() {
        TenantContext.setHospitalId(1L);
        PatientWithWardVO p = new PatientWithWardVO();
        p.setId(100L);
        p.setHospitalId(2L);
        when(patientOverviewMapper.selectPatientWithWard(100L)).thenReturn(p);

        BusinessException ex = assertThrows(BusinessException.class, () -> service.overview(100L));
        assertEquals(403, ex.getCode());
    }

    @Test
    void overview_throwsWhenPatientMissing() {
        when(patientOverviewMapper.selectPatientWithWard(999L)).thenReturn(null);
        assertThrows(BusinessException.class, () -> service.overview(999L));
    }
}
