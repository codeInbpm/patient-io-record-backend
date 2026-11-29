package com.patient.io.dto;

import lombok.Data;
import javax.validation.constraints.NotBlank;
import javax.validation.constraints.Pattern;

@Data
public class NurseBindDTO {
    @NotBlank(message = "工号不能为空")
    @Pattern(regexp = "^[A-Za-z0-9_-]{2,20}$", message = "工号格式仅支持2-20位字母、数字、下划线或横杠")
    private String jobNumber;

    private Long hospitalId;
    private Long deptId;
}
