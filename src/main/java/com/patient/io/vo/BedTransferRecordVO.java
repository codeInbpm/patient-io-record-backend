package com.patient.io.vo;

import lombok.Data;

import java.time.LocalDateTime;

@Data
public class BedTransferRecordVO {
    private Long id;
    private Long patientId;
    private String patientName;
    private String hospitalNo;
    private Long fromWardId;
    private String fromWardName;
    private Long fromBedId;
    private String fromBedNo;
    private Long toWardId;
    private String toWardName;
    private Long toBedId;
    private String toBedNo;
    private String transferScope;
    private String reasonCode;
    private String reasonText;
    private LocalDateTime effectiveTime;
    private String status;
    private Long confirmNurseId;
    private String confirmNurseName;
    private Boolean isForMe;
    private Long displacedPatientId;
    private Long displacedToBedId;
    private String displacedToBedNo;
    private String operatorName;
    private String operatorRole;
    private LocalDateTime appliedTime;
    private String failReason;
    private String message;
}
