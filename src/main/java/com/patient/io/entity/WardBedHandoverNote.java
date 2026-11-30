package com.patient.io.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 电子活页交班本-逐床黑红字与待办记录（对应 ward_bed_handover_note 表，含 hospital_id，无 is_deleted 列）
 */
@Data
@TableName("ward_bed_handover_note")
public class WardBedHandoverNote implements Serializable {
    private static final long serialVersionUID = 1L;

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long hospitalId;
    private Long wardId;
    private Long patientId;
    private Long bedId;
    private String bedNo;
    private String noteType;      // BASE / RED / TODO
    private String content;
    private Integer isStar;       // 0 / 1
    private LocalDate shiftDate;
    private String shiftCode;
    private String status;        // ACTIVE / DONE / ARCHIVED
    private Long doneBy;
    private String doneByName;
    private LocalDateTime doneTime;
    private String source;        // MANUAL / SPECIAL_SYNC
    private Long createdBy;
    private String createdByName;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;
}
