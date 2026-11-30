package com.patient.io.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 排班班次定义实体（对应 shift_definition 表，hospital_id=0 为平台默认，无 is_deleted 列）
 */
@Data
@TableName("shift_definition")
public class ShiftDefinition implements Serializable {
    private static final long serialVersionUID = 1L;

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long hospitalId;
    private String shiftCode;
    private String shiftName;
    private String shortName;
    private Integer isWorkShift;
    private Integer needHandover;
    private Integer crossDay;
    private String timeDesc;
    private String segmentsJson;
    private String color;
    private Integer sortOrder;
    private Integer status;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;
}
