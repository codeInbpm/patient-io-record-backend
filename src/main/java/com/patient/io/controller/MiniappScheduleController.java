package com.patient.io.controller;

import com.patient.io.common.Result;
import com.patient.io.service.ScheduleService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 小程序端排班查看接口（直接同步后台排班数据，含上一班/下一班交接人解析）
 */
@RestController
@RequestMapping("/v1/schedule")
public class MiniappScheduleController {

    @Autowired
    private ScheduleService scheduleService;

    /** 我的本周排班 + 选中日期上一班/下一班交接人 */
    @GetMapping("/my-week")
    public Result<Map<String, Object>> myWeek(
            @RequestParam(value = "weekStart", required = false) String weekStart,
            @RequestParam(value = "date", required = false) String date,
            @RequestParam(value = "wardId", required = false) Long wardId) {
        return Result.success(scheduleService.getMyWeekSchedule(weekStart, date, wardId));
    }

    /** 所属病区整周排班矩阵（同步后台排班表） */
    @GetMapping("/ward-week")
    public Result<Map<String, Object>> wardWeek(
            @RequestParam(value = "wardId", required = false) Long wardId,
            @RequestParam(value = "weekStart", required = false) String weekStart) {
        return Result.success(scheduleService.getMobileWardWeekSchedule(wardId, weekStart));
    }
}
