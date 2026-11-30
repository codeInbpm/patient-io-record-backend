package com.patient.io.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 出入量记录删除留痕实体（对应 record_delete_log 表，无 hospital_id 与 is_deleted 列）
 */
@Data
@TableName("record_delete_log")
public class RecordDeleteLog implements Serializable {
    private static final long serialVersionUID = 1L;

    @TableId(type = IdType.AUTO)
    private Long id;
    private String category;      // INTAKE / OUTPUT
    private Long recordId;
    private Long patientId;
    private BigDecimal amount;
    private String itemName;
    private LocalDateTime recordTime;
    private String reason;
    private Long operatorId;
    private String operatorRole;
    private LocalDateTime createTime;
}
