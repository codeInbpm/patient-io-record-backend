package com.patient.io.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;

/**
 * 医院级内置角色权限覆盖。
 * 当某家医院管理员（或超管在具体医院视图下）修改内置角色（除 SUPER_ADMIN/HOSPITAL_ADMIN 外）权限时，
 * 写入本表以实现租户隔离，不影响平台默认模板及其他医院。
 */
@Data
@TableName("sys_hospital_role_permission")
public class SysHospitalRolePermission implements Serializable {
    private static final long serialVersionUID = 1L;

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long hospitalId;
    private Long roleId;
    private String permCode;
}
