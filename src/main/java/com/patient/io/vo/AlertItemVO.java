package com.patient.io.vo;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * 全局告警条目（由实时规则聚合生成，处置状态来自 alert_ack）
 */
@Data
public class AlertItemVO {

    /** 稳定唯一键，如 BALANCE:12:2026-11-28 */
    private String key;
    /** BALANCE / INFUSION / ASSIGN / HANDOVER */
    private String type;
    private String typeLabel;
    /** HIGH / MID / LOW */
    private String level;
    private String levelLabel;

    private String title;
    private String detail;

    private Long patientId;
    private String patientName;
    private String bedNo;
    private Long wardId;
    private String wardName;
    private Long refId;

    /** 前端定位用：patient / infusion / assignment / handover */
    private String target;

    /** OPEN / NOTIFIED / ACKED / RESOLVED / CLOSED */
    private String status;
    private String statusLabel;
    private String ownerName;
    private LocalDateTime ackTime;
    private LocalDateTime closeTime;
    private String note;

    /** 责任护士（第一责任人） */
    private Long assigneeId;
    private String assigneeName;
    /** 患者当前的责任护士（来自 nurse_patient_relation，实时事实，未通知时也有值） */
    private Long primaryNurseId;
    private String primaryNurseName;
    private LocalDateTime notifiedAt;
    private LocalDateTime acceptTime;
    private LocalDateTime resolveTime;
    /** 到点自动关闭的时间；为空表示未进入待关闭阶段 */
    private LocalDateTime autoCloseAt;

    /** REVIEW-手动复核关闭 / AUTO-超时自动关闭 / FORCE-管理者强制关闭 */
    private String closeMode;
    private String closeModeLabel;
    private String closeReason;
    private String closeNote;
    private String closeMeasures;
    private Boolean bedsideVerified;
    private String closerName;
    private String closerRole;

    /** true 表示业务数据已恢复、由处置快照还原出来的历史条目 */
    private boolean archived;

    private LocalDateTime occurredAt;
    /** 已持续分钟 */
    private long minutes;
}
