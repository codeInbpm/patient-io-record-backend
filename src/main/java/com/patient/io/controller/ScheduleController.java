package com.patient.io.controller;

import com.patient.io.common.Result;
import com.patient.io.dto.ScheduleDtos;
import com.patient.io.service.ScheduleService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * 护士排班、换班与责任组/床位/交班绑定接口
 */
@RestController
@RequestMapping("/v1/admin/schedule")
public class ScheduleController {

    @Autowired
    private ScheduleService scheduleService;

    /** 获取标准班次定义（6个工作班次 + 3个休假标记） */
    @GetMapping("/shifts")
    public Result<List<Map<String, Object>>> shifts() {
        return Result.success(scheduleService.listShiftDefinitions());
    }

    /** 获取病区责任组配置 */
    @GetMapping("/duty-groups")
    public Result<List<Map<String, Object>>> dutyGroups(@RequestParam("wardId") Long wardId) {
        return Result.success(scheduleService.listDutyGroups(wardId));
    }

    /** 保存病区责任组配置 */
    @PostMapping("/duty-groups")
    public Result<List<Map<String, Object>>> saveDutyGroups(@RequestBody @Validated ScheduleDtos.SaveDutyGroups dto) {
        return Result.success(scheduleService.saveDutyGroups(dto));
    }

    /** 获取某周排班矩阵（周一~周日） */
    @GetMapping("/week")
    public Result<Map<String, Object>> week(
            @RequestParam("wardId") Long wardId,
            @RequestParam(value = "weekStart", required = false) String weekStart) {
        return Result.success(scheduleService.getWeekSchedule(wardId, weekStart));
    }

    /** 保存/修改/清除单个排班格 */
    @PostMapping("/cell")
    public Result<Void> saveCell(@RequestBody @Validated ScheduleDtos.SaveCell dto) {
        scheduleService.saveCell(dto);
        return Result.success();
    }

    /** 一键复制上周排班到目标周 */
    @PostMapping("/copy-week")
    public Result<Map<String, Object>> copyWeek(@RequestBody @Validated ScheduleDtos.CopyWeek dto) {
        return Result.success(scheduleService.copyWeek(dto));
    }

    /** 换班（互换）或顶班（代班） */
    @PostMapping("/swap")
    public Result<Map<String, Object>> swap(@RequestBody @Validated ScheduleDtos.SwapRequest dto) {
        return Result.success(scheduleService.swapOrReplace(dto));
    }

    /** 换班/调班历史记录 */
    @GetMapping("/swap-logs")
    public Result<List<Map<String, Object>>> swapLogs(
            @RequestParam("wardId") Long wardId,
            @RequestParam(value = "limit", required = false) Integer limit) {
        return Result.success(scheduleService.listSwapLogs(wardId, limit));
    }

    /** 一键将指定日期的排班责任组同步绑定到病区床位与在院患者 */
    @PostMapping("/sync-beds")
    public Result<Map<String, Object>> syncBeds(@RequestBody @Validated ScheduleDtos.SyncBedsRequest dto) {
        return Result.success(scheduleService.syncScheduleToBeds(dto));
    }

    /** 交班工作台联动：查询某日期+班次的当班交班护士与下一班接班护士 */
    @GetMapping("/handover-roster")
    public Result<Map<String, Object>> handoverRoster(
            @RequestParam("wardId") Long wardId,
            @RequestParam(value = "date", required = false) String date,
            @RequestParam(value = "shiftCode", required = false) String shiftCode) {
        return Result.success(scheduleService.getHandoverRoster(wardId, date, shiftCode));
    }
}
