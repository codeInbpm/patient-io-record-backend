package com.patient.io.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 告警处置流水实体（对应 alert_action_log 表，含 hospital_id，无 is_deleted 列）
 */
@Data
@TableName("alert_action_log")
public class AlertActionLog implements Serializable {
    private static final long serialVersionUID = 1L;

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long hospitalId;
    private String alertKey;
    private String alertType;
    private String action;
    private String fromStatus;
    private String toStatus;
    private Long operatorId;
    private String operatorName;
    private String operatorRole;
    private String targetName;
    private String channel;
    private String note;
    private LocalDateTime createTime;
}
