package com.patient.io.dto;

import lombok.Data;

import javax.validation.constraints.NotBlank;
import javax.validation.constraints.NotNull;
import java.time.LocalDateTime;

@Data
public class BedTransferDTO {

    @NotNull(message = "患者ID不能为空")
    private Long patientId;

    @NotNull(message = "目标床位ID不能为空")
    private Long targetBedId;

    /** 目标病区ID（跨病区时必传，不传则默认同病区） */
    private Long targetWardId;

    @NotBlank(message = "请选择调床原因")
    private String reasonCode;

    /** 调床原因补充说明（当 reasonCode=OTHER 时必填） */
    private String reasonDetail;

    /** 生效时间，默认立即生效（null 或不晚于当前1分钟视为立即生效） */
    private LocalDateTime effectiveTime;
}
