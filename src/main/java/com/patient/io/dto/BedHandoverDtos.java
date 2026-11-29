package com.patient.io.dto;

import lombok.Data;

import javax.validation.constraints.NotBlank;
import javax.validation.constraints.NotNull;

public final class BedHandoverDtos {

    private BedHandoverDtos() {
    }

    @Data
    public static class AddNote {
        @NotNull(message = "病区ID不能为空")
        private Long wardId;
        @NotNull(message = "病患ID不能为空")
        private Long patientId;
        /** BASE-黑字底稿(持续延续), RED-红字重点, TODO-待办/明日检查(跨班滚存) */
        @NotBlank(message = "记录类型不能为空")
        private String noteType;
        @NotBlank(message = "内容不能为空")
        private String content;
        private Integer isStar;
        private String shiftDate; // 默认今天
        private String shiftCode;
    }

    @Data
    public static class GenerateReport {
        @NotNull(message = "病区ID不能为空")
        private Long wardId;
        private String shiftDate;
        private String shiftCode;
    }
}
