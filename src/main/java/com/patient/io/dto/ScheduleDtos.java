package com.patient.io.dto;

import lombok.Data;

import javax.validation.constraints.NotBlank;
import javax.validation.constraints.NotNull;
import java.util.List;

public final class ScheduleDtos {

    private ScheduleDtos() {
    }

    @Data
    public static class SaveCell {
        @NotNull(message = "病区ID不能为空")
        private Long wardId;
        @NotNull(message = "医护ID不能为空")
        private Long nurseId;
        @NotBlank(message = "排班日期不能为空")
        private String scheduleDate; // yyyy-MM-dd
        /** 留空表示清除该日排班 */
        private String shiftCode;
        private Long dutyGroupId;
        private String bedRange;
        private Integer isLeader;
        private Integer isBackup;
        private String remark;
        private String reason;
    }

    @Data
    public static class CopyWeek {
        @NotNull(message = "病区ID不能为空")
        private Long wardId;
        @NotBlank(message = "源周起始日期不能为空")
        private String fromWeekStart; // yyyy-MM-dd (周一)
        @NotBlank(message = "目标周起始日期不能为空")
        private String toWeekStart;   // yyyy-MM-dd (周一)
        private Boolean overwrite;    // 是否覆盖目标周已有排班
    }

    @Data
    public static class SwapRequest {
        @NotNull(message = "病区ID不能为空")
        private Long wardId;
        /** SWAP-两人互换, REPLACE-顶班/代班 */
        @NotBlank(message = "换班类型不能为空")
        private String swapType;
        @NotNull(message = "原医护ID不能为空")
        private Long fromNurseId;
        @NotBlank(message = "原排班日期不能为空")
        private String fromDate;
        @NotNull(message = "目标医护ID不能为空")
        private Long toNurseId;
        /** 互换时可指定目标日期；顶班时默认与 fromDate 相同 */
        private String toDate;
        /** 顶班时原护士变为的班次，默认 REST(休) */
        private String fromAfterShift;
        private String reason;
        /** 换班后若涉及当日排班，是否自动同步床位绑定 */
        private Boolean syncBeds;
    }

    @Data
    public static class DutyGroupItem {
        private Long id;
        @NotBlank(message = "组编码不能为空")
        private String groupCode;
        @NotBlank(message = "组名称不能为空")
        private String groupName;
        @NotNull(message = "起始床号不能为空")
        private Integer bedStart;
        @NotNull(message = "结束床号不能为空")
        private Integer bedEnd;
        private Integer sortOrder;
    }

    @Data
    public static class SaveDutyGroups {
        @NotNull(message = "病区ID不能为空")
        private Long wardId;
        private List<DutyGroupItem> groups;
    }

    @Data
    public static class SyncBedsRequest {
        @NotNull(message = "病区ID不能为空")
        private Long wardId;
        private String scheduleDate; // 默认今天
        /** 是否先清空该病区现有床位分配再按排班重建，默认 true */
        private Boolean replaceAll;
        /**
         * 同步模式：
         * - DAY（默认）：白班4组分床（按各责任组 bed_range 分配，排除主班/护士长/护理员）
         * - EVENING：傍晚全区接管（17:00-19:30，日七为主 + 两头班辅助，接管全病区所有床位）
         * - NIGHT：夜班全区值守（19:30-次日07:30，夜班为主 + 两头班辅助，接管全病区所有床位）
         */
        private String syncMode;
    }
}
