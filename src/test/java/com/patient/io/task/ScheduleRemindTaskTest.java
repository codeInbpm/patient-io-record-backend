package com.patient.io.task;

import com.patient.io.mapper.NurseScheduleMapper;
import com.patient.io.service.ScheduleService;
import com.patient.io.service.WechatNoticeService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ScheduleRemindTaskTest {

    private ScheduleRemindTask task;
    private NurseScheduleMapper scheduleMapper;
    private ScheduleService scheduleService;
    private WechatNoticeService wechatNoticeService;
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void setUp() {
        task = new ScheduleRemindTask();
        scheduleMapper = mock(NurseScheduleMapper.class);
        scheduleService = spy(new ScheduleService());
        ReflectionTestUtils.setField(scheduleService, "nurseScheduleMapper", scheduleMapper);
        wechatNoticeService = mock(WechatNoticeService.class);
        jdbcTemplate = mock(JdbcTemplate.class);

        ReflectionTestUtils.setField(task, "nurseScheduleMapper", scheduleMapper);
        ReflectionTestUtils.setField(task, "scheduleService", scheduleService);
        ReflectionTestUtils.setField(task, "wechatNoticeService", wechatNoticeService);
        ReflectionTestUtils.setField(task, "jdbcTemplate", jdbcTemplate);
    }

    @Test
    void computeRemindSchedule_earlyShiftMovesToPrevEvening() {
        ScheduleService.RemindSchedule rs = scheduleService.computeRemindSchedule(
                LocalDate.of(2026, 12, 2), LocalTime.of(7, 30));
        assertNotNull(rs);
        assertTrue(rs.isEarlyShiftAdjusted());
        assertEquals(LocalDateTime.of(2026, 12, 1, 21, 0), rs.getRemindAt());
    }

    @Test
    void computeRemindSchedule_nightShiftUsesExactThreeHoursBefore() {
        ScheduleService.RemindSchedule rs = scheduleService.computeRemindSchedule(
                LocalDate.of(2026, 12, 1), LocalTime.of(19, 30));
        assertNotNull(rs);
        assertFalse(rs.isEarlyShiftAdjusted());
        assertEquals(LocalDateTime.of(2026, 12, 1, 16, 30), rs.getRemindAt());
    }

    @Test
    void processRemindersAt_sendsNightShiftAt1630WithPrevNurseAndSkipsDuplicate() {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", 101L);
        row.put("hospital_id", 1L);
        row.put("ward_id", 36L);
        row.put("ward_name", "心内科一病区");
        row.put("nurse_id", 16L);
        row.put("real_name", "李梅");
        row.put("schedule_date", "2026-12-01");
        row.put("shift_code", "NIGHT");
        row.put("shift_name", "夜班");
        row.put("duty_group_id", 1L);
        row.put("duty_group_name", "责1");
        row.put("bed_range", "1-9");
        row.put("segments_json", "[{\"start\":\"19:30\",\"end\":\"07:30\"}]");

        Map<String, Object> prevNurse = new LinkedHashMap<>();
        prevNurse.put("nurse_id", 9L);
        prevNurse.put("real_name", "王芳");
        prevNurse.put("shift_code", "DAY_7");
        prevNurse.put("shift_name", "日七班");
        prevNurse.put("duty_group_id", 1L);
        prevNurse.put("duty_group_name", "责1");

        when(scheduleMapper.selectWorkSchedulesForRemind(any(), any()))
                .thenReturn(Collections.singletonList(row));
        when(scheduleMapper.selectDutyNurses(eq(36L), eq(LocalDate.of(2026, 12, 1)), anyList()))
                .thenReturn(Collections.singletonList(prevNurse));
        when(jdbcTemplate.queryForObject(anyString(), eq(Integer.class), any(), any(), any()))
                .thenReturn(0, 1); // 第一次未发送，第二次已发送
        when(wechatNoticeService.sendToNurseOrAdmins(anyLong(), anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(true);

        // 16:30 恰好到达夜班前 3 小时，应推送 1 条且内容含上一班交班人「王芳」
        int sent1 = task.processRemindersAt(LocalDateTime.of(2026, 12, 1, 16, 30));
        assertEquals(1, sent1);
        verify(wechatNoticeService, times(1)).sendToNurseOrAdmins(
                eq(16L), eq("上班前排班提醒"), contains("心内科一病区"), eq("李梅 · 夜班"),
                argThat(c -> c.contains("19:30") && c.contains("王芳")), anyString());

        // 16:35 再次扫描，已记录防重，不再重复发送
        int sent2 = task.processRemindersAt(LocalDateTime.of(2026, 12, 1, 16, 35));
        assertEquals(0, sent2);
        verify(wechatNoticeService, times(1)).sendToNurseOrAdmins(anyLong(), anyString(), anyString(), anyString(), anyString(), anyString());
    }
}
