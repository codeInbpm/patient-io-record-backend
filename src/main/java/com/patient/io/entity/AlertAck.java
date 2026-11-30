package com.patient.io.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 告警处置状态实体（对应 alert_ack 表，含 hospital_id，无 is_deleted 列）
 */
@Data
@TableName("alert_ack")
public class AlertAck implements Serializable {
    private static final long serialVersionUID = 1L;

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long hospitalId;
    private String alertKey;
    private String alertType;
    private Long refId;
    private Long patientId;
    private Long wardId;
    private String level;
    private String status;            // OPEN / NOTIFIED / ACKED / RESOLVED / CLOSED
    private Long ownerId;
    private String ownerName;
    private LocalDateTime ackTime;
    private LocalDateTime closeTime;
    private String note;

    private Long assigneeId;
    private String assigneeName;
    private LocalDateTime notifiedAt;
    private Integer notifyCount;
    private LocalDateTime acceptTime;
    private LocalDateTime resolveTime;
    private LocalDateTime autoCloseAt;
    private String closeMode;         // REVIEW / AUTO / FORCE
    private String closeReason;
    private String closeNote;
    private String closeMeasures;
    private Integer bedsideVerified;  // 1 / 0
    private Long closerId;
    private String closerName;
    private String closerRole;
    private String snapshot;

    private LocalDateTime createTime;
    private LocalDateTime updateTime;
}
