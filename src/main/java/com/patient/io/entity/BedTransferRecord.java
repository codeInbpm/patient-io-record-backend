package com.patient.io.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;
import java.util.Date;

/**
 * 调床/转科申请记录与预约生效队列。
 */
@Data
@TableName("bed_transfer_record")
public class BedTransferRecord implements Serializable {
    private static final long serialVersionUID = 1L;

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long hospitalId;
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
    /** SAME_WARD / CROSS_WARD */
    private String transferScope;
    private String reasonCode;
    private String reasonText;
    private LocalDateTime effectiveTime;
    /** APPLIED / PENDING / PENDING_CONFIRM / FAILED / CANCELLED */
    private String status;
    private Long confirmNurseId;
    private String confirmNurseName;
    private Long displacedPatientId;
    private Long displacedToBedId;
    private String displacedToBedNo;
    private Long operatorId;
    private String operatorType;
    private String operatorName;
    private String operatorRole;
    private LocalDateTime appliedTime;
    private String failReason;
    private Date createTime;
    private Date updateTime;
}
