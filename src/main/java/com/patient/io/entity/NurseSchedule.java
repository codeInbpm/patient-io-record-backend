package com.patient.io.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 护士排班记录实体（对应 nurse_schedule 表，含 hospital_id，无 is_deleted 列）
 */
@Data
@TableName("nurse_schedule")
public class NurseSchedule implements Serializable {
    private static final long serialVersionUID = 1L;

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long hospitalId;
    private Long wardId;
    private Long nurseId;
    private LocalDate scheduleDate;
    private String shiftCode;
    private Long dutyGroupId;
    private String dutyGroupName;
    private String bedRange;
    private Integer isLeader;
    private Integer isBackup;
    private String remark;
    private Long createdBy;
    private Long updatedBy;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;
}
