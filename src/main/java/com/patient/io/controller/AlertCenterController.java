package com.patient.io.controller;

import com.patient.io.common.Result;
import com.patient.io.service.AlertCenterService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * 全局告警中心
 *
 * 闭环动作：通知（notify）→ 接单（accept）→ 上报已处理（resolve）→ 复核关闭（review-close）。
 * 未复核的告警由定时任务在配置时限后自动关闭，关闭方式与手动复核分开记录。
 */
@RestController
@RequestMapping("/v1/admin/alerts")
public class AlertCenterController {

    @Autowired
    private AlertCenterService alertCenterService;

    @GetMapping
    public Result<Map<String, Object>> list(@RequestParam(required = false) Long wardId,
                                            @RequestParam(required = false) String type,
                                            @RequestParam(required = false) String status) {
        return Result.success(alertCenterService.list(wardId, type, status));
    }

    /** 顶栏铃铛未读数 */
    @GetMapping("/badge")
    public Result<Map<String, Object>> badge() {
        return Result.success(alertCenterService.badge());
    }

    /** 处置时间线（只追加的流水） */
    @GetMapping("/timeline")
    public Result<List<Map<String, Object>>> timeline(@RequestParam String key) {
        return Result.success(alertCenterService.timeline(key));
    }

    /** 通知责任护士；已通知未接单时再次调用即催办 */
    @PostMapping("/notify")
    public Result<Void> notify(@RequestBody Map<String, Object> body) {
        Long assigneeId = body.get("assigneeId") == null ? null : Long.valueOf(String.valueOf(body.get("assigneeId")));
        String channel = body.get("channel") == null ? null : String.valueOf(body.get("channel"));
        alertCenterService.notify(text(body.get("key")), assigneeId, channel);
        return Result.success();
    }

    /** 责任护士接单 */
    @PostMapping("/accept")
    public Result<Void> accept(@RequestBody Map<String, String> body) {
        alertCenterService.accept(body.get("key"));
        return Result.success();
    }

    /** 兼容旧版前端：认领等同接单 */
    @PostMapping("/ack")
    public Result<Void> ack(@RequestBody Map<String, String> body) {
        alertCenterService.accept(body.get("key"));
        return Result.success();
    }

    /** 责任护士上报已处理，进入待复核（超时自动关闭） */
    @PostMapping("/resolve")
    public Result<Void> resolve(@RequestBody Map<String, String> body) {
        alertCenterService.resolve(body.get("key"), body.get("note"));
        return Result.success();
    }

    /** 护士长复核关闭 */
    @PostMapping("/review-close")
    public Result<Void> reviewClose(@RequestBody Map<String, Object> body) {
        Boolean bedside = body.get("bedsideVerified") == null
                ? null : Boolean.valueOf(String.valueOf(body.get("bedsideVerified")));
        alertCenterService.reviewClose(text(body.get("key")), text(body.get("reason")),
                text(body.get("note")), text(body.get("measures")), bedside);
        return Result.success();
    }

    /** 管理者强制关闭（留痕标记 FORCE） */
    @PostMapping("/close")
    public Result<Void> close(@RequestBody Map<String, String> body) {
        alertCenterService.close(body.get("key"), body.get("note"));
        return Result.success();
    }

    /** 手动触发自动关闭扫描（运维/测试用，权限同告警写） */
    @PostMapping("/auto-close")
    public Result<Integer> autoClose() {
        return Result.success(alertCenterService.autoCloseExpired());
    }

    private static String text(Object value) {
        return value == null ? null : String.valueOf(value);
    }
}
