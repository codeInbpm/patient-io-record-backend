package com.patient.io.dto;

import lombok.Data;

import javax.validation.constraints.NotBlank;

@Data
public class BedTransferConfirmDTO {

    /**
     * 处理方式：
     * MOVE_OCCUPANT = 将目标床原在床患者移到本病区其他空床，再把转科病人放入目标床
     * REASSIGN_TARGET = 原在床患者不动，将转科病人直接改派到本病区其他空床
     */
    @NotBlank(message = "请选择确认处理方式")
    private String actionMode;

    /** 当 actionMode=MOVE_OCCUPANT 时必传：目标床原患者移动到的新空床ID */
    private Long moveOccupantToBedId;

    /** 当 actionMode=REASSIGN_TARGET 时必传：转科病人改派到的新空床ID */
    private Long reassignToBedId;
}
