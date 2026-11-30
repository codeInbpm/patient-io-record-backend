package com.patient.io.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 交班记录（对应 shift_handover 表，含 hospital_id，无 is_deleted 列）
 */
@Data
@TableName("shift_handover")
public class ShiftHandover implements Serializable {
    private static final long serialVersionUID = 1L;

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long hospitalId;
    private Long wardId;
    private LocalDate shiftDate;
    private String shiftType;      // DAY / NIGHT
    private String status;         // DRAFT / SUBMITTED / RECEIVED
    private String memo;
    private String reportText;
    private String statsJson;
    private Integer patientCount;
    private Long submitBy;
    private String submitByName;
    private LocalDateTime submitTime;
    private Long receiverId;
    private String receiverName;
    private LocalDateTime receiveTime;
    private String signatureUrl;
    private String targetReceiverIds;
    private String targetReceiverNames;
    private Integer handoverBedCount;
    private String handoverBedNos;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;
}
