package com.patient.io.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 排班换班/调班日志实体（对应 nurse_schedule_swap_log 表，含 hospital_id，无 is_deleted 列）
 */
@Data
@TableName("nurse_schedule_swap_log")
public class NurseScheduleSwapLog implements Serializable {
    private static final long serialVersionUID = 1L;

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long hospitalId;
    private Long wardId;
    private String swapType;
    private Long fromNurseId;
    private String fromNurseName;
    private LocalDate fromDate;
    private String fromShiftBefore;
    private String fromShiftAfter;
    private Long toNurseId;
    private String toNurseName;
    private LocalDate toDate;
    private String toShiftBefore;
    private String toShiftAfter;
    private String reason;
    private Long operatorId;
    private String operatorName;
    private LocalDateTime createTime;
}
