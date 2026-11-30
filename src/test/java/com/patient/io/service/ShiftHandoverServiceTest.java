package com.patient.io.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.patient.io.common.BusinessException;
import com.patient.io.common.TenantContext;
import com.patient.io.common.UserContext;
import com.patient.io.dto.HandoverSaveDTO;
import com.patient.io.entity.Nurse;
import com.patient.io.entity.ShiftHandover;
import com.patient.io.mapper.DailySummaryMapper;
import com.patient.io.mapper.InfusionRecordMapper;
import com.patient.io.mapper.NurseMapper;
import com.patient.io.mapper.PatientMapper;
import com.patient.io.mapper.RecordCorrectionRequestMapper;
import com.patient.io.mapper.ShiftHandoverMapper;
import com.patient.io.mapper.SysAdminUserMapper;
import com.patient.io.mapper.WardMapper;
import com.patient.io.vo.ShiftHandoverVO;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDate;
import java.util.Collections;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ShiftHandoverServiceTest {

    @Mock private ShiftHandoverMapper shiftHandoverMapper;
    @Mock private PatientMapper patientMapper;
    @Mock private RecordCorrectionRequestMapper correctionRequestMapper;
    @Mock private DailySummaryMapper dailySummaryMapper;
    @Mock private InfusionRecordMapper infusionRecordMapper;
    @Mock private WardMapper wardMapper;
    @Mock private NurseMapper nurseMapper;
    @Mock private SysAdminUserMapper adminUserMapper;

    @InjectMocks
    private ShiftHandoverService service;

    @AfterEach
    void tearDown() {
        UserContext.clear();
        TenantContext.clear();
    }

    @Test
    void save_insertsNewDraftWhenNotExists() {
        TenantContext.setHospitalId(1L);

        ShiftHandoverVO created = new ShiftHandoverVO();
        created.setId(10L);
        created.setStatus("DRAFT");
        created.setShiftType("NIGHT");
        when(shiftHandoverMapper.selectCurrent(eq(36L), eq(LocalDate.of(2026, 11, 30)), eq("NIGHT")))
                .thenReturn(null)
                .thenReturn(created);

        HandoverSaveDTO dto = new HandoverSaveDTO();
        dto.setWardId(36L);
        dto.setShiftDate("2026-11-30");
        dto.setShiftType("NIGHT");
        dto.setMemo("注意观察1床引流");

        ShiftHandoverVO res = service.save(dto);

        verify(shiftHandoverMapper).insert(any(ShiftHandover.class));
        assertEquals("草稿", res.getStatusLabel());
        assertTrue(res.isEditable());
    }

    @Test
    void submit_collectsStatsAndTransitionsDraftToSubmitted() {
        UserContext.set(new UserContext.CurrentUserInfo(1L, "hn", "HEAD_NURSE"));

        ShiftHandoverVO draft = new ShiftHandoverVO();
        draft.setId(10L);
        draft.setWardId(36L);
        draft.setStatus("DRAFT");
        draft.setMemo("夜班注意");

        ShiftHandoverVO submitted = new ShiftHandoverVO();
        submitted.setId(10L);
        submitted.setWardId(36L);
        submitted.setStatus("SUBMITTED");

        when(shiftHandoverMapper.selectDetailById(10L)).thenReturn(draft, submitted);
        when(patientMapper.selectCount(any(LambdaQueryWrapper.class))).thenReturn(18L);
        when(correctionRequestMapper.selectCount(any(LambdaQueryWrapper.class))).thenReturn(2L);
        when(dailySummaryMapper.selectCount(any(LambdaQueryWrapper.class))).thenReturn(1L);
        when(infusionRecordMapper.selectCount(any(LambdaQueryWrapper.class))).thenReturn(3L);

        Nurse hn = new Nurse();
        hn.setRealName("张洁护士长");
        when(nurseMapper.selectById(1L)).thenReturn(hn);

        ShiftHandoverVO res = service.submit(10L);

        verify(shiftHandoverMapper).update(isNull(), any(LambdaUpdateWrapper.class));
        assertEquals("已提交", res.getStatusLabel());
        assertTrue(res.isReopenable());
    }

    @Test
    void receiveWithSignature_blocksCrossWardNurseWith403() {
        UserContext.set(new UserContext.CurrentUserInfo(2L, "nurse", "NURSE"));

        ShiftHandoverVO vo = new ShiftHandoverVO();
        vo.setId(10L);
        vo.setWardId(36L);
        vo.setStatus("SUBMITTED");
        when(shiftHandoverMapper.selectDetailById(10L)).thenReturn(vo);

        Nurse nurse = new Nurse();
        nurse.setId(2L);
        nurse.setWardId(99L);
        when(nurseMapper.selectById(2L)).thenReturn(nurse);

        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.receiveWithSignature(10L, "王护士", "http://minio/sign.png"));
        assertEquals(403, ex.getCode());
    }

    @Test
    void pendingForNurse_countsSubmittedItems() {
        ShiftHandoverVO v1 = new ShiftHandoverVO();
        v1.setId(1L);
        v1.setStatus("SUBMITTED");
        when(shiftHandoverMapper.selectPendingForNurse(any(), eq(36L), any()))
                .thenReturn(Collections.singletonList(v1));

        Map<String, Object> res = service.pendingForNurse(36L);
        assertEquals(1, res.get("pendingCount"));
    }
}
