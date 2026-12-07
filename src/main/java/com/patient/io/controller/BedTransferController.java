package com.patient.io.controller;

import com.patient.io.common.Result;
import com.patient.io.dto.BedTransferConfirmDTO;
import com.patient.io.dto.BedTransferDTO;
import com.patient.io.service.BedTransferService;
import com.patient.io.vo.BedTransferOptionsVO;
import com.patient.io.vo.BedTransferRecordVO;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/v1/bed-transfers")
public class BedTransferController {

    @Autowired
    private BedTransferService bedTransferService;

    /**
     * 获取调床/转科申请弹窗所需选项（当前床位、可选病区、目标病区床位及状态、原因选项）
     */
    @GetMapping("/options")
    public Result<BedTransferOptionsVO> getTransferOptions(
            @RequestParam Long patientId,
            @RequestParam(required = false) Long wardId) {
        return Result.success(bedTransferService.getTransferOptions(patientId, wardId));
    }

    /**
     * 提交调床/转科申请
     */
    @PostMapping
    public Result<BedTransferRecordVO> submitTransfer(@RequestBody @Validated BedTransferDTO dto) {
        return Result.success(bedTransferService.submitTransfer(dto));
    }

    /**
     * 查询目标病区待确认的转科/调床申请
     */
    @GetMapping("/pending-confirm")
    public Result<List<BedTransferRecordVO>> listPendingConfirm(@RequestParam Long wardId) {
        return Result.success(bedTransferService.listPendingConfirm(wardId));
    }

    /**
     * 目标责任护士手动确认接收转科申请（腾出原床或改派空床）
     */
    @PostMapping("/{id}/confirm")
    public Result<BedTransferRecordVO> confirmTransfer(
            @PathVariable Long id,
            @RequestBody @Validated BedTransferConfirmDTO dto) {
        return Result.success(bedTransferService.confirmTransfer(id, dto));
    }

    /**
     * 查询患者调床/转科留痕记录
     */
    @GetMapping("/patient/{patientId}")
    public Result<List<BedTransferRecordVO>> listByPatient(@PathVariable Long patientId) {
        return Result.success(bedTransferService.listByPatient(patientId));
    }
}
