package com.patient.io.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.patient.io.common.UserContext;
import com.patient.io.dto.BedHandoverDtos;
import com.patient.io.entity.DailySummary;
import com.patient.io.entity.InfusionRecord;
import com.patient.io.entity.Nurse;
import com.patient.io.entity.Patient;
import com.patient.io.entity.ShiftHandoverSpecial;
import com.patient.io.entity.WardBedHandoverNote;
import com.patient.io.mapper.DailySummaryMapper;
import com.patient.io.mapper.InfusionRecordMapper;
import com.patient.io.mapper.NurseMapper;
import com.patient.io.mapper.PatientMapper;
import com.patient.io.mapper.ShiftHandoverSpecialMapper;
import com.patient.io.mapper.SysAdminUserMapper;
import com.patient.io.mapper.WardBedHandoverNoteMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class BedHandoverServiceTest {

    @Mock private PatientMapper patientMapper;
    @Mock private ShiftHandoverSpecialMapper shiftHandoverSpecialMapper;
    @Mock private InfusionRecordMapper infusionRecordMapper;
    @Mock private DailySummaryMapper dailySummaryMapper;
    @Mock private WardBedHandoverNoteMapper noteMapper;
    @Mock private SysAdminUserMapper adminUserMapper;
    @Mock private NurseMapper nurseMapper;
    @Mock private ScheduleService scheduleService;
    @Mock private ShiftHandoverService shiftHandoverService;

    @InjectMocks
    private BedHandoverService service;

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    @Test
    @SuppressWarnings("unchecked")
    void getSheet_combinesSpecialPipesInfusionsAbnormalIoAndNotes() {
        when(scheduleService.listDutyGroups(36L)).thenReturn(Collections.emptyList());
        when(scheduleService.getHandoverRoster(eq(36L), eq("2026-11-30"), eq("NIGHT")))
                .thenReturn(Collections.emptyMap());

        Patient p = new Patient();
        p.setId(100L);
        p.setBedId(1L);
        p.setBedNo("01床");
        p.setPatientName("张三");
        p.setNursingLevel("LEVEL_1");
        p.setNeedIoRecord(1);
        p.setAdmissionDate(LocalDate.of(2026, 11, 30));
        when(patientMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(Collections.singletonList(p));

        ShiftHandoverSpecial sp = new ShiftHandoverSpecial();
        sp.setId(8L);
        sp.setPipePiccJson("[{\"patientId\":100,\"bedNo\":\"01床\",\"time\":\"08:00\"}]");
        sp.setTemperatureAbnormalJson("[{\"patientId\":100,\"bedNo\":\"01床\",\"val\":\"38.5\"}]");
        when(shiftHandoverSpecialMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(sp);

        InfusionRecord inf = new InfusionRecord();
        inf.setPatientId(100L);
        inf.setCapacity(500);
        inf.setUsageType("IV");
        when(infusionRecordMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(Collections.singletonList(inf));

        DailySummary abn = new DailySummary();
        abn.setPatientId(100L);
        abn.setTotalIntake(new BigDecimal("2000"));
        abn.setTotalOutput(new BigDecimal("300"));
        when(dailySummaryMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(Collections.singletonList(abn));

        WardBedHandoverNote todo = new WardBedHandoverNote();
        todo.setId(50L);
        todo.setPatientId(100L);
        todo.setNoteType("TODO");
        todo.setContent("明晨复查血常规");
        todo.setIsStar(1);
        todo.setStatus("ACTIVE");
        when(noteMapper.selectActiveNotesForSheet(36L, LocalDate.of(2026, 11, 30)))
                .thenReturn(Collections.singletonList(todo));

        Map<String, Object> sheet = service.getSheet(36L, "2026-11-30", "NIGHT", null);
        List<Map<String, Object>> beds = (List<Map<String, Object>>) sheet.get("beds");
        assertEquals(1, beds.size());

        Map<String, Object> bed = beds.get(0);
        assertEquals(true, bed.get("hasStar"));
        assertEquals(true, bed.get("hasRedHighlight"));
        List<String> autoBase = (List<String>) bed.get("autoBaseTags");
        assertTrue(autoBase.contains("PICC(08:00)"));
        List<String> autoRed = (List<String>) bed.get("autoRedAlerts");
        assertEquals(3, autoRed.size());
    }

    @Test
    void addNote_populatesIdFromMybatisPlusInsert() {
        UserContext.set(new UserContext.CurrentUserInfo(2L, "nurse", "NURSE"));

        Patient p = new Patient();
        p.setId(100L);
        p.setHospitalId(1L);
        p.setBedId(1L);
        p.setBedNo("01床");
        when(patientMapper.selectById(100L)).thenReturn(p);

        Nurse n = new Nurse();
        n.setRealName("王护士");
        when(nurseMapper.selectById(2L)).thenReturn(n);

        doAnswer(inv -> {
            WardBedHandoverNote arg = inv.getArgument(0);
            arg.setId(777L);
            return 1;
        }).when(noteMapper).insert(any(WardBedHandoverNote.class));

        BedHandoverDtos.AddNote dto = new BedHandoverDtos.AddNote();
        dto.setWardId(36L);
        dto.setPatientId(100L);
        dto.setNoteType("TODO");
        dto.setContent("明晨空腹");
        dto.setIsStar(1);

        Map<String, Object> res = service.addNote(dto);
        assertEquals(777L, res.get("id"));
    }

    @Test
    void toggleDone_andToggleStar_andDeleteNote() {
        WardBedHandoverNote active = new WardBedHandoverNote();
        active.setId(50L);
        active.setStatus("ACTIVE");
        active.setIsStar(0);
        when(noteMapper.selectById(50L)).thenReturn(active);

        Map<String, Object> doneRes = service.toggleDone(50L);
        assertEquals("DONE", doneRes.get("status"));

        Map<String, Object> starRes = service.toggleStar(50L);
        assertEquals(true, starRes.get("isStar"));

        service.deleteNote(50L);
        verify(noteMapper, times(2)).update(isNull(), any(LambdaUpdateWrapper.class));
        verify(noteMapper).deleteById(50L);
    }
}
