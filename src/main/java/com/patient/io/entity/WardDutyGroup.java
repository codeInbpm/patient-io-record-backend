package com.patient.io.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 病区责任组床位配置实体（对应 ward_duty_group 表，含 hospital_id，无 is_deleted 列）
 */
@Data
@TableName("ward_duty_group")
public class WardDutyGroup implements Serializable {
    private static final long serialVersionUID = 1L;

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long hospitalId;
    private Long wardId;
    private String groupCode;
    private String groupName;
    private Integer bedStart;
    private Integer bedEnd;
    private String bedRangeDesc;
    private Integer sortOrder;
    private Integer status;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;
}
