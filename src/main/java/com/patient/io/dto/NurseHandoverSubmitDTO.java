package com.patient.io.dto;

import lombok.Data;

import java.util.List;

/**
 * 小程序端责任护士直接提交本班交班入参
 */
@Data
public class NurseHandoverSubmitDTO {
    private Long wardId;
    private String shiftDate;
    /** 6 个标准工作班次之一：DAY_7 / DAY / MORNING / ELEVEN_7 / SPLIT / NIGHT */
    private String shiftType;
    /** 给接班护士的重点口头叮嘱 */
    private String memo;
    /** 自定义交班报告（可选；为空且 useBedSheet!=false 时自动从电子活页交班本汇总） */
    private String reportText;
    /** 指定的下一班接班护士 ID 列表（支持单选或多选；为空时自动按排班表下一班填充） */
    private List<Long> targetReceiverIds;
    /** 是否自动汇总当前班次电子活页交班本，默认 true */
    private Boolean useBedSheet;
}
