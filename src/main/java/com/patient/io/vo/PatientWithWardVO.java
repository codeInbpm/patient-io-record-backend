package com.patient.io.vo;

import lombok.Data;

import java.time.LocalDate;

/**
 * 患者 360 概览中「患者基础档案 + 所属病区」联表查询结果
 */
@Data
public class PatientWithWardVO {
    private Long id;
    private Long hospitalId;
    private String patientName;
    private String bedNo;
    private String hospitalNo;
    private Integer gender;
    private Integer age;
    private Long wardId;
    private String wardName;
    private String building;
    private String diagnosis;
    private String nursingLevel;
    private LocalDate admissionDate;
    private Double weight;
    private String drainageTubes;
    private Integer status;
}
