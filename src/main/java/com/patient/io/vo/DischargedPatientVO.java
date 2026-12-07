package com.patient.io.vo;

import lombok.Data;

import java.time.LocalDateTime;

@Data
public class DischargedPatientVO {
    private Long id;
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
    /** 前端展示状态文案，如“已出院”或“已转科至 7#7A眼科病房 1床” */
    private String statusText;
    /** 是否锁定全部后续操作（已转科/已出院均只读，转出强调不可操作） */
    private Boolean locked;
}
