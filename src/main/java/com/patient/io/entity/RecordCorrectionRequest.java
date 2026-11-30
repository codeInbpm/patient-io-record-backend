package com.patient.io.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 患者记错反馈 / 异常症状反馈实体（对应 record_correction_request 表，无 hospital_id 与 is_deleted 列）
 */
@Data
@TableName("record_correction_request")
public class RecordCorrectionRequest implements Serializable {
    private static final long serialVersionUID = 1L;

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long recordId;
    private String category;      // INTAKE / OUTPUT / SYMPTOM
    private Long patientId;
    private BigDecimal amount;
    private String itemName;
    private LocalDateTime recordTime;
    private String remark;
    private String reason;
    private Long requesterId;
    private String requesterRole;
    private String status;        // PENDING / HANDLED / REJECTED / RECORDED
    private Long handlerId;
    private LocalDateTime handleTime;
    private LocalDateTime createTime;

    // P0 扩展字段（供 FeedbackCenterService 复用，默认 null 不参与 INSERT）
    private String level;         // HIGH / MID / LOW
    private String source;        // MINIAPP / FAMILY
    private Long wardId;
    private String handleAction;  // FIX / CONFIRM / REJECT / REFER / REPLY / DEFER
    private String handleNote;
    private String handlerName;
    private BigDecimal correctedAmount;
    private LocalDateTime deferUntil;
    private String syncStatus;    // PENDING / SYNCED
}
