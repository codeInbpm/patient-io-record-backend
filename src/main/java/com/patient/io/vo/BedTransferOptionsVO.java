package com.patient.io.vo;

import lombok.Data;

import java.util.List;

@Data
public class BedTransferOptionsVO {
    private Long patientId;
    private String patientName;
    private String hospitalNo;
    private Long currentWardId;
    private String currentWardName;
    private Long currentBedId;
    private String currentBedNo;

    /** 是否具备跨病区调床权限（仅护士长/管理员） */
    private Boolean canCrossWard;

    /** 选定目标病区ID */
    private Long targetWardId;
    private String targetWardName;

    /** 可选病区列表 */
    private List<WardOption> wards;

    /** 目标病区床位列表（已按床号自然排序，含占用/停用状态） */
    private List<BedOption> beds;

    /** 预设调床原因选项 */
    private List<ReasonOption> reasons;

    @Data
    public static class WardOption {
        private Long id;
        private String wardName;
        private String building;
        private String department;
    }

    @Data
    public static class BedOption {
        private Long id;
        private Long wardId;
        private String roomNo;
        private String bedNo;
        /** 0-空床, 1-已占用 */
        private Integer status;
        /** 1-启用, 0-停用 */
        private Integer enabled;
        /** 是否为当前床位 */
        private Boolean isCurrent;
        /** 是否可选（启用且非当前床位） */
        private Boolean selectable;
        /** 若目标床被占用或有责任护士，是否需对方手动确认 */
        private Boolean requiresConfirm;
        private Long occupantPatientId;
        private String occupantPatientName;
        private Long dutyNurseId;
        private String dutyNurseName;
        /** 状态提示，如“空闲”“已占用(张三北)”“已停用”“当前床位” */
        private String stateLabel;
    }

    @Data
    public static class ReasonOption {
        private String code;
        private String label;
    }
}
