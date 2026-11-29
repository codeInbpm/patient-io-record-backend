package com.patient.io.dto;

import lombok.Data;

/**
 * 补液巡视打卡入参
 */
@Data
public class InfusionPatrolDTO {
    /** 当前滴速（滴/分），可选 */
    private Integer dripRate;
    /** 估算剩余量（ml），可选 */
    private Integer remainingMl;
    /** 巡视状态：NORMAL / ABNORMAL，默认 NORMAL */
    private String status;
    /** 异常原因，逗号分隔或文本 */
    private String abnormalReason;
    /** 巡视备注 */
    private String remark;
}
