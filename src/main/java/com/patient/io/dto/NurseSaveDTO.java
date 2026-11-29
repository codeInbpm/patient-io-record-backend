package com.patient.io.dto;

import lombok.Data;
import javax.validation.constraints.NotBlank;
import javax.validation.constraints.Pattern;

@Data
public class NurseSaveDTO {
    private Long id; // 编辑时传入

    @NotBlank(message = "工号不能为空")
    @Pattern(regexp = "^[A-Za-z0-9_-]{2,20}$", message = "工号格式仅支持2-20位字母、数字、下划线或横杠")
    private String jobNumber;

    @NotBlank(message = "护士姓名不能为空")
    private String realName;

    private String role;       // HEAD_NURSE/RESPONSIBLE/NIGHT_ROTATION/PRIMARY_DUTY/OTHER/CARE_WORKER
    private String nurseLevel; // 能级：N0/N1/N2/N3/N4/无
    private Integer workYears; // 工龄(年)
    private Long hospitalId;
    private String hospitalName;
    private Long deptId;
    private String department;
    private String building;
    private Long wardId;
    private String wardName;
    private String phone;
}
