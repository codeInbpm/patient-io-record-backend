package com.patient.io.controller;

import com.patient.io.common.Result;
import com.patient.io.dto.BedHandoverDtos;
import com.patient.io.service.BedHandoverService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/**
 * 电子活页交班本接口（逐床黑红字底稿 + 跨班滚存待办 + 与图5特殊事项簿实时联动）
 */
@RestController
@RequestMapping({"/v1/admin/bed-handover", "/v1/handover/bed-sheet"})
public class BedHandoverController {

    @Autowired
    private BedHandoverService bedHandoverService;

    /** 获取整张电子活页交班本 */
    @GetMapping("/sheet")
    public Result<Map<String, Object>> sheet(
            @RequestParam("wardId") Long wardId,
            @RequestParam(value = "date", required = false) String date,
            @RequestParam(value = "shiftCode", required = false) String shiftCode,
            @RequestParam(value = "dutyGroupId", required = false) Long dutyGroupId) {
        return Result.success(bedHandoverService.getSheet(wardId, date, shiftCode, dutyGroupId));
    }

    /** 为某张病床新增黑字底稿 / 红字重点 / 跨班待办 */
    @PostMapping("/note")
    public Result<Map<String, Object>> addNote(@RequestBody @Validated BedHandoverDtos.AddNote dto) {
        return Result.success(bedHandoverService.addNote(dto));
    }

    /** 一键勾选/取消待办完成状态 */
    @PostMapping("/note/{id}/toggle-done")
    public Result<Map<String, Object>> toggleDone(@PathVariable("id") Long id) {
        return Result.success(bedHandoverService.toggleDone(id));
    }

    /** 一键切换重点标星(★) */
    @PostMapping("/note/{id}/toggle-star")
    public Result<Map<String, Object>> toggleStar(@PathVariable("id") Long id) {
        return Result.success(bedHandoverService.toggleStar(id));
    }

    /** 删除交班记录（兼容 DELETE 与 POST） */
    @DeleteMapping("/note/{id}")
    public Result<Void> deleteNote(@PathVariable("id") Long id) {
        bedHandoverService.deleteNote(id);
        return Result.success();
    }

    @PostMapping("/note/{id}/delete")
    public Result<Void> deleteNoteByPost(@PathVariable("id") Long id) {
        bedHandoverService.deleteNote(id);
        return Result.success();
    }

    /** 一键将当前电子活页交班本汇总写入交班报告草稿 */
    @PostMapping("/generate-report")
    public Result<Map<String, Object>> generateReport(@RequestBody @Validated BedHandoverDtos.GenerateReport dto) {
        return Result.success(bedHandoverService.generateReportToHandover(dto));
    }
}
