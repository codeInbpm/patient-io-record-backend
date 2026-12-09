package com.patient.io.controller;

import com.patient.io.common.Result;
import com.patient.io.dto.SubscribeReportDTO;
import com.patient.io.dto.SubscribeToggleDTO;
import com.patient.io.service.MiniappSubscribeService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/**
 * 微信小程序一次性订阅消息（静默蓄水配额池）接口
 */
@RestController
@RequestMapping("/v1/subscribe")
@RequiredArgsConstructor
public class SubscribeController {

    private final MiniappSubscribeService miniappSubscribeService;

    @GetMapping("/status")
    public Result<Map<String, Object>> getMyStatus() {
        return Result.success(miniappSubscribeService.getMyStatus());
    }

    @PostMapping("/report")
    public Result<Map<String, Object>> reportSubscribe(@RequestBody SubscribeReportDTO dto) {
        return Result.success(miniappSubscribeService.reportSubscribe(dto));
    }

    @PostMapping("/toggle")
    public Result<Void> toggleRemind(@RequestBody SubscribeToggleDTO dto) {
        miniappSubscribeService.toggleRemind(dto);
        return Result.success();
    }
}
