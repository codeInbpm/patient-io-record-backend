package com.patient.io.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.patient.io.common.TenantContext;
import com.patient.io.common.UserContext;
import com.patient.io.dto.ScheduleDtos;
import com.patient.io.entity.Bed;
import com.patient.io.entity.Nurse;
import com.patient.io.entity.NurseSchedule;
import com.patient.io.entity.NurseScheduleSwapLog;
import com.patient.io.entity.Patient;
import com.patient.io.entity.ShiftDefinition;
import com.patient.io.entity.WardDutyGroup;
import com.patient.io.mapper.BedMapper;
import com.patient.io.mapper.NurseMapper;
import com.patient.io.mapper.NursePatientRelationMapper;
import com.patient.io.mapper.NurseScheduleMapper;
import com.patient.io.mapper.NurseScheduleSwapLogMapper;
import com.patient.io.mapper.PatientMapper;
import com.patient.io.mapper.ShiftDefinitionMapper;
import com.patient.io.mapper.SysAdminUserMapper;
import com.patient.io.mapper.WardDutyGroupMapper;
import com.patient.io.mapper.WardMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDate;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ScheduleServiceTest {

    @Mock private ShiftDefinitionMapper shiftDefinitionMapper;
    @Mock private WardDutyGroupMapper wardDutyGroupMapper;
    @Mock private NurseScheduleMapper nurseScheduleMapper;
    @Mock private NurseScheduleSwapLogMapper swapLogMapper;
    @Mock private NurseMapper nurseMapper;
    @Mock private BedMapper bedMapper;
    @Mock private PatientMapper patientMapper;
    @Mock private NursePatientRelationMapper relationMapper;
    @Mock private WardMapper wardMapper;
    @Mock private SysAdminUserMapper adminUserMapper;

    @InjectMocks
    private ScheduleService service;

    @AfterEach
    void tearDown() {
        UserContext.clear();
        TenantContext.clear();
    }

    @Test
    void listShiftDefinitions_mapsFlagsAndJsonSegments() {
        ShiftDefinition def = new ShiftDefinition();
        def.setId(1L);
        def.setShiftCode("NIGHT");
        def.setShiftName("夜班");
        def.setShortName("夜");
        def.setIsWorkShift(1);
        def.setNeedHandover(1);
        def.setCrossDay(1);
        def.setSegmentsJson("[{\"start\":\"19:30\",\"end\":\"07:30\"}]");
        when(shiftDefinitionMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(Collections.singletonList(def));

        List<Map<String, Object>> list = service.listShiftDefinitions();
        assertEquals(1, list.size());
        assertEquals(true, list.get(0).get("isWorkShift"));
        assertEquals(true, list.get(0).get("crossDay"));
        assertEquals(1, ((List<?>) list.get(0).get("segments")).size());
    }

    @Test
    void saveCell_insertsNewScheduleWithDutyGroupDefaults() {
        TenantContext.setHospitalId(1L);
        UserContext.set(new UserContext.CurrentUserInfo(1L, "hn", "HEAD_NURSE"));

        Nurse n = new Nurse();
        n.setRealName("王护士");
        when(nurseMapper.selectById(2L)).thenReturn(n);
        when(nurseScheduleMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(null);

        WardDutyGroup g = new WardDutyGroup();
        g.setId(10L);
        g.setGroupName("责1");
        g.setBedRangeDesc("1-9");
        when(wardDutyGroupMapper.selectById(10L)).thenReturn(g);

        ScheduleDtos.SaveCell dto = new ScheduleDtos.SaveCell();
        dto.setWardId(36L);
        dto.setNurseId(2L);
        dto.setScheduleDate("2026-11-30");
        dto.setShiftCode("DAY_7");
        dto.setDutyGroupId(10L);
        dto.setIsLeader(1);

        service.saveCell(dto);

        verify(nurseScheduleMapper).insert(any(NurseSchedule.class));
    }

    @Test
    void swapOrReplace_replaceUpdatesOriginalNurseAndWritesSwapLog() {
        TenantContext.setHospitalId(1L);
        UserContext.set(new UserContext.CurrentUserInfo(1L, "hn", "HEAD_NURSE"));

        Nurse n1 = new Nurse(); n1.setRealName("王护士");
        Nurse n2 = new Nurse(); n2.setRealName("李护士");
        Nurse hn = new Nurse(); hn.setRealName("张洁护士长");
        when(nurseMapper.selectById(2L)).thenReturn(n1);
        when(nurseMapper.selectById(3L)).thenReturn(n2);
        when(nurseMapper.selectById(1L)).thenReturn(hn);

        NurseSchedule fromCell = new NurseSchedule();
        fromCell.setId(100L);
        fromCell.setShiftCode("NIGHT");
        fromCell.setDutyGroupId(10L);
        fromCell.setDutyGroupName("责1");
        when(nurseScheduleMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(fromCell, (NurseSchedule) null);

        ScheduleDtos.SwapRequest dto = new ScheduleDtos.SwapRequest();
        dto.setWardId(36L);
        dto.setSwapType("REPLACE");
        dto.setFromNurseId(2L);
        dto.setFromDate("2026-11-30");
        dto.setToNurseId(3L);
        dto.setFromAfterShift("SICK_LEAVE");

        Map<String, Object> resp = service.swapOrReplace(dto);

        assertEquals("REPLACE", resp.get("swapType"));
        verify(nurseScheduleMapper).insert(any(NurseSchedule.class));
        verify(nurseScheduleMapper).update(isNull(), any(LambdaUpdateWrapper.class));
        verify(swapLogMapper).insert(any(NurseScheduleSwapLog.class));
    }

    @Test
    void syncScheduleToBeds_bindsBedsAndPatientsViaXmlUpsert() {
        TenantContext.setHospitalId(1L);
        UserContext.set(new UserContext.CurrentUserInfo(1L, "hn", "HEAD_NURSE"));

        Map<String, Object> duty = new LinkedHashMap<>();
        duty.put("nurse_id", 2L);
        duty.put("is_work_shift", 1);
        duty.put("bed_range", "1-2");
        when(nurseScheduleMapper.selectDutyRowsForBedSync(36L, LocalDate.of(2026, 11, 30)))
                .thenReturn(Collections.singletonList(duty));

        Bed b1 = new Bed(); b1.setId(11L); b1.setBedNo("01床");
        Bed b2 = new Bed(); b2.setId(12L); b2.setBedNo("02床");
        when(bedMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(Arrays.asList(b1, b2));

        Patient p1 = new Patient(); p1.setId(101L); p1.setBedId(11L);
        when(patientMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(Collections.singletonList(p1));
        when(nurseScheduleMapper.upsertNursePatientRelation(anyLong(), eq(2L), eq(36L), any(), anyLong(), eq(1L)))
                .thenReturn(1);

        ScheduleDtos.SyncBedsRequest req = new ScheduleDtos.SyncBedsRequest();
        req.setWardId(36L);
        req.setScheduleDate("2026-11-30");
        req.setReplaceAll(true);

        Map<String, Object> res = service.syncScheduleToBeds(req);
        assertEquals(1, res.get("nurseCount"));
        assertEquals(2, res.get("bedBoundCount"));
        assertEquals(1, res.get("patientBoundCount"));
        verify(relationMapper).delete(any(LambdaQueryWrapper.class));
    }

    @Test
    void getHandoverRoster_queriesCurrentAndNextShiftViaXml() {
        when(nurseScheduleMapper.selectDutyNurses(eq(36L), any(), anyList())).thenReturn(Collections.emptyList());

        Map<String, Object> res = service.getHandoverRoster(36L, "2026-11-30", "NIGHT");
        assertEquals("2026-12-01", res.get("nextDate"));
        verify(nurseScheduleMapper, times(2)).selectDutyNurses(eq(36L), any(), anyList());
    }
}
