package com.patient.io.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;
import java.util.Date;

/**
 * 出区/出院与跨病区转出归档表。
 * 支撑工作台「今出区」「全出区」及原病区“已转科至***（锁定操作）”留痕展示。
 */
@Data
@TableName("patient_discharge_log")
public class PatientDischargeLog implements Serializable {
    private static final long serialVersionUID = 1L;

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long hospitalId;
    private Long patientId;
    private String patientName;
    private String hospitalNo;
    private Integer gender;
    private Integer age;
    private Long wardId;
    private String wardName;
    private String bedNo;
    private String diagnosis;
    private String admissionType;
    private String sourceWardName;
    /** DISCHARGED=办理出院, TRANSFERRED_OUT=跨病区转出 */
    private String dischargeType;
    private Long toWardId;
    private String toWardName;
    private String toBedNo;
    private Long dutyNurseId;
    private String dutyNurseName;
    private String operatorName;
    private LocalDateTime dischargeTime;
    private Date createTime;
}
