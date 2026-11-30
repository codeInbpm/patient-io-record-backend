package com.patient.io.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;
import java.util.Map;

/**
 * RBAC 复杂联表与聚合查询 Mapper（XML 实现）
 */
@Mapper
public interface RbacQueryMapper {

    @InterceptorIgnore(tenantLine = "true")
    Map<String, Object> selectAdminAccountRow(@Param("userId") Long userId);

    @InterceptorIgnore(tenantLine = "true")
    Map<String, Object> selectNurseAccountRow(@Param("userId") Long userId);

    @InterceptorIgnore(tenantLine = "true")
    List<Map<String, Object>> selectRolesWithCounts(@Param("hospitalId") Long hospitalId);

    @InterceptorIgnore(tenantLine = "true")
    long countAccounts(@Param("hospitalId") Long hospitalId,
                       @Param("userType") String userType,
                       @Param("keyword") String keyword,
                       @Param("status") Integer status,
                       @Param("roleCode") String roleCode);

    @InterceptorIgnore(tenantLine = "true")
    List<Map<String, Object>> selectAccountPage(@Param("hospitalId") Long hospitalId,
                                                @Param("userType") String userType,
                                                @Param("keyword") String keyword,
                                                @Param("status") Integer status,
                                                @Param("roleCode") String roleCode,
                                                @Param("limit") int limit,
                                                @Param("offset") int offset);

    @InterceptorIgnore(tenantLine = "true")
    List<Map<String, Object>> selectActiveGrantsForAccounts(@Param("adminIds") List<Long> adminIds,
                                                            @Param("nurseIds") List<Long> nurseIds);

    @InterceptorIgnore(tenantLine = "true")
    List<Map<String, Object>> selectAccountRoles(@Param("userType") String userType,
                                                 @Param("userId") Long userId);
}
