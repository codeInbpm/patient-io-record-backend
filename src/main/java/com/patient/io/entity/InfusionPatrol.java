package com.patient.io.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 补液巡视打卡记录（F13）
 */
@Data
@TableName("infusion_patrol")
public class InfusionPatrol implements Serializable {
    private static final long serialVersionUID = 1L;

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long hospitalId;
    private Long wardId;
    private Long infusionId;
    private Long patientId;
    private String bedNo;
    private String patientName;

    /** 当前滴速数值，可选 */
    private Integer dripRate;

    /** 速度单位：DROP_MIN(滴/分), ML_H(ml/h) */
    private String dripUnit;

    /** 估算剩余液量（ml），可选 */
    private Integer remainingMl;

    /** NORMAL / ABNORMAL */
    private String status;

    /** 异常原因（如 滴速过快、穿刺点红肿、管路受压等） */
    private String abnormalReason;

    /** 巡视备注 */
    private String remark;

    private Long nurseId;
    private String nurseName;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime patrolTime;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime createTime;
}
