package com.patient.io.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.patient.io.common.BusinessException;
import com.patient.io.common.TenantContext;
import com.patient.io.common.UserContext;
import com.patient.io.dto.RbacDtos;
import com.patient.io.entity.SysAdminUser;
import com.patient.io.entity.SysAuditLog;
import com.patient.io.entity.SysHospitalRolePermission;
import com.patient.io.entity.SysRole;
import com.patient.io.mapper.NurseMapper;
import com.patient.io.mapper.RbacQueryMapper;
import com.patient.io.mapper.SysAdminUserMapper;
import com.patient.io.mapper.SysAuditLogMapper;
import com.patient.io.mapper.SysHospitalRolePermissionMapper;
import com.patient.io.mapper.SysPermissionMapper;
import com.patient.io.mapper.SysRoleMapper;
import com.patient.io.mapper.SysRolePermissionMapper;
import com.patient.io.mapper.SysUserRoleMapper;
import com.patient.io.service.AuditService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class RbacServiceMigrationTest {

    @Mock private SysRoleMapper roleMapper;
    @Mock private SysPermissionMapper permissionMapper;
    @Mock private SysRolePermissionMapper rolePermissionMapper;
    @Mock private SysHospitalRolePermissionMapper hospitalRolePermissionMapper;
    @Mock private SysUserRoleMapper userRoleMapper;
    @Mock private SysAdminUserMapper adminUserMapper;
    @Mock private NurseMapper nurseMapper;
    @Mock private RbacQueryMapper rbacQueryMapper;
    @Mock private SysAuditLogMapper auditLogMapper;
    @Mock private AuditService auditService;

    @InjectMocks
    private RbacServiceImpl rbacService;

    @AfterEach
    void tearDown() {
        UserContext.clear();
        TenantContext.clear();
    }

    @Test
    void listRoles_mapsXmlResultToCamelCase() {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", 1L);
        row.put("role_code", "HEAD_NURSE");
        row.put("role_name", "护士长");
        row.put("builtin", 1);
        row.put("status", 1);
        row.put("perm_count", 15);
        row.put("user_count", 3);
        when(rbacQueryMapper.selectRolesWithCounts(1L)).thenReturn(Collections.singletonList(row));

        List<Map<String, Object>> roles = rbacService.listRoles(1L);
        assertEquals(1, roles.size());
        assertEquals("HEAD_NURSE", roles.get(0).get("roleCode"));
        assertEquals(15, roles.get(0).get("permCount"));
    }

    @Test
    void saveRolePermissions_rejectsUnknownPermissionCode() {
        SysRole role = new SysRole();
        role.setId(10L);
        role.setBuiltin(0);
        role.setHospitalId(1L);
        when(roleMapper.selectById(10L)).thenReturn(role);
        when(permissionMapper.selectCount(any(LambdaQueryWrapper.class))).thenReturn(1L);

        assertThrows(BusinessException.class,
                () -> rbacService.saveRolePermissions(10L, Arrays.asList("valid:perm", "invalid:perm")));
    }

    @Test
    void toggleAccountStatus_protectsLastHospitalAdmin() {
        UserContext.set(new UserContext.CurrentUserInfo(99L, "super", "SUPER_ADMIN", "ADMIN"));

        Map<String, Object> target = new LinkedHashMap<>();
        target.put("user_id", 2L);
        target.put("hospital_id", 1L);
        target.put("real_name", "院管A");
        when(rbacQueryMapper.selectAdminAccountRow(2L)).thenReturn(target);

        SysAdminUser admin = new SysAdminUser();
        admin.setId(2L);
        admin.setRole("HOSPITAL_ADMIN");
        admin.setHospitalId(1L);
        admin.setStatus(1);
        when(adminUserMapper.selectById(2L)).thenReturn(admin);
        when(adminUserMapper.selectCount(any(LambdaQueryWrapper.class))).thenReturn(0L);

        assertThrows(BusinessException.class, () -> rbacService.toggleAccountStatus("ADMIN", 2L, 0));
        verify(adminUserMapper, never()).updateById(any());
    }

    @Test
    @SuppressWarnings("unchecked")
    void listAccounts_delegatesPagingAndBatchRoleLoadingToXml() {
        TenantContext.setHospitalId(1L);

        Map<String, Object> account = new LinkedHashMap<>();
        account.put("user_type", "NURSE");
        account.put("user_id", 5L);
        account.put("login_name", "100001");
        account.put("real_name", "张洁");
        account.put("hospital_id", 1L);
        account.put("status", 1);

        Map<String, Object> grant = new LinkedHashMap<>();
        grant.put("user_type", "NURSE");
        grant.put("user_id", 5L);
        grant.put("role_id", 3L);
        grant.put("role_code", "HEAD_NURSE");
        grant.put("role_name", "护士长");
        grant.put("builtin", 1);

        when(rbacQueryMapper.countAccounts(1L, null, "张", 1, null)).thenReturn(1L);
        when(rbacQueryMapper.selectAccountPage(1L, null, "张", 1, null, 20, 0))
                .thenReturn(Collections.singletonList(account));
        when(rbacQueryMapper.selectActiveGrantsForAccounts(Collections.emptyList(), Collections.singletonList(5L)))
                .thenReturn(Collections.singletonList(grant));

        Map<String, Object> res = rbacService.listAccounts("张", null, 1, null, 1, 20);
        assertEquals(1L, res.get("total"));
        List<Map<String, Object>> list = (List<Map<String, Object>>) res.get("list");
        assertEquals(1, list.size());
        assertEquals(1, ((List<?>) list.get(0).get("roles")).size());
    }

    @Test
    @SuppressWarnings("unchecked")
    void listAuditLogs_usesMybatisPlusPage() {
        SysAuditLog logItem = new SysAuditLog();
        logItem.setId(1L);
        logItem.setAction("ROLE_SAVE");
        logItem.setUsername("admin");
        logItem.setCreateTime(new Date());

        Page<SysAuditLog> page = new Page<>(1, 20);
        page.setTotal(1);
        page.setRecords(Collections.singletonList(logItem));
        when(auditLogMapper.selectPage(any(Page.class), any(LambdaQueryWrapper.class))).thenReturn(page);

        Map<String, Object> res = rbacService.listAuditLogs("admin", "ROLE_SAVE", "SUCCESS", "2026-11-01", "2026-11-30", 1, 20);
        assertEquals(1L, res.get("total"));
        assertEquals(1, ((List<?>) res.get("list")).size());
    }

    @Test
    void saveRole_superAdminCanCreatePlatformOrHospitalRoleWithoutTenant() {
        UserContext.set(new UserContext.CurrentUserInfo(1L, "admin", "SUPER_ADMIN", "ADMIN"));
        when(roleMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(null);
        doAnswer(inv -> {
            SysRole r = inv.getArgument(0);
            r.setId(101L);
            return 1;
        }).when(roleMapper).insert(any(SysRole.class));

        RbacDtos.RoleSave platformDto = new RbacDtos.RoleSave();
        platformDto.setRoleCode("PLAT_QA");
        platformDto.setRoleName("平台质控");
        platformDto.setHospitalId(0L);
        Map<String, Object> savedPlatform = rbacService.saveRole(null, platformDto);
        assertEquals(0L, savedPlatform.get("hospitalId"));

        RbacDtos.RoleSave hospDto = new RbacDtos.RoleSave();
        hospDto.setRoleCode("HOSP2_CLERK");
        hospDto.setRoleName("二院文员");
        hospDto.setHospitalId(2L);
        Map<String, Object> savedHosp = rbacService.saveRole(null, hospDto);
        assertEquals(2L, savedHosp.get("hospitalId"));
    }

    @Test
    void saveRole_hospitalAdminForcedToOwnTenantAndBlockedFromAllScope() {
        UserContext.set(new UserContext.CurrentUserInfo(2L, "h1admin", "HOSPITAL_ADMIN", "ADMIN"));
        TenantContext.setHospitalId(1L);

        RbacDtos.RoleSave badScope = new RbacDtos.RoleSave();
        badScope.setRoleCode("H1_BAD");
        badScope.setRoleName("越权范围");
        badScope.setDataScope("ALL");
        assertThrows(BusinessException.class, () -> rbacService.saveRole(1L, badScope));

        when(roleMapper.selectOne(any(LambdaQueryWrapper.class))).thenReturn(null);
        doAnswer(inv -> {
            SysRole r = inv.getArgument(0);
            r.setId(201L);
            return 1;
        }).when(roleMapper).insert(any(SysRole.class));

        RbacDtos.RoleSave dto = new RbacDtos.RoleSave();
        dto.setRoleCode("H1_NURSE_LEAD");
        dto.setRoleName("一院组长");
        dto.setHospitalId(2L); // 试图越权指定二院
        dto.setDataScope("WARD");
        Map<String, Object> saved = rbacService.saveRole(1L, dto);
        assertEquals(1L, saved.get("hospitalId"));
    }

    @Test
    void listRoles_hospitalAdminAlwaysIsolatedToOwnTenant() {
        UserContext.set(new UserContext.CurrentUserInfo(2L, "h1admin", "HOSPITAL_ADMIN", "ADMIN"));
        TenantContext.setHospitalId(1L);
        when(rbacQueryMapper.selectRolesWithCounts(1L)).thenReturn(Collections.emptyList());

        rbacService.listRoles(2L);
        verify(rbacQueryMapper).selectRolesWithCounts(1L);
        verify(rbacQueryMapper, never()).selectRolesWithCounts(2L);
    }

    @Test
    void deleteRole_hospitalAdminCannotDeleteBuiltinOrOtherHospitalRole() {
        UserContext.set(new UserContext.CurrentUserInfo(2L, "h1admin", "HOSPITAL_ADMIN", "ADMIN"));
        TenantContext.setHospitalId(1L);

        SysRole builtinRole = new SysRole();
        builtinRole.setId(3L);
        builtinRole.setRoleCode("HEAD_NURSE");
        builtinRole.setBuiltin(1);
        builtinRole.setHospitalId(0L);
        when(roleMapper.selectById(3L)).thenReturn(builtinRole);
        assertThrows(BusinessException.class, () -> rbacService.deleteRole(3L, true));

        SysRole otherHospRole = new SysRole();
        otherHospRole.setId(9L);
        otherHospRole.setRoleCode("H2_CUSTOM");
        otherHospRole.setBuiltin(0);
        otherHospRole.setHospitalId(2L);
        when(roleMapper.selectById(9L)).thenReturn(otherHospRole);
        assertThrows(BusinessException.class, () -> rbacService.deleteRole(9L, true));
    }

    @Test
    void saveRolePermissions_hospitalAdminCanAssignHospitalViewButNotHospitalManage() {
        UserContext.set(new UserContext.CurrentUserInfo(2L, "h1admin", "HOSPITAL_ADMIN", "ADMIN"));
        TenantContext.setHospitalId(1L);

        SysRole role = new SysRole();
        role.setId(30L);
        role.setRoleCode("H1_SUB_ADMIN");
        role.setRoleName("一院2号管理");
        role.setBuiltin(0);
        role.setHospitalId(1L);
        when(roleMapper.selectById(30L)).thenReturn(role);
        when(permissionMapper.selectCount(any(LambdaQueryWrapper.class))).thenReturn(2L);
        when(rolePermissionMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(Collections.emptyList());

        assertDoesNotThrow(() -> rbacService.saveRolePermissions(30L, Arrays.asList("dashboard:view", "hospital:view")));

        assertThrows(BusinessException.class,
                () -> rbacService.saveRolePermissions(30L, Arrays.asList("dashboard:view", "hospital:manage")));
    }

    @Test
    void saveRolePermissions_blocksBuiltinSuperAdminAndHospitalAdmin() {
        UserContext.set(new UserContext.CurrentUserInfo(1L, "admin", "SUPER_ADMIN", "ADMIN"));

        SysRole superRole = new SysRole();
        superRole.setId(1L);
        superRole.setRoleCode("SUPER_ADMIN");
        superRole.setBuiltin(1);
        superRole.setHospitalId(0L);
        when(roleMapper.selectById(1L)).thenReturn(superRole);
        assertThrows(BusinessException.class,
                () -> rbacService.saveRolePermissions(1L, Collections.singletonList("dashboard:view"), 0L));

        SysRole hospAdminRole = new SysRole();
        hospAdminRole.setId(2L);
        hospAdminRole.setRoleCode("HOSPITAL_ADMIN");
        hospAdminRole.setBuiltin(1);
        hospAdminRole.setHospitalId(0L);
        when(roleMapper.selectById(2L)).thenReturn(hospAdminRole);
        assertThrows(BusinessException.class,
                () -> rbacService.saveRolePermissions(2L, Collections.singletonList("dashboard:view"), 1L));
    }

    @Test
    void saveRolePermissions_hospitalAdminOverridesBuiltinRoleIsolatedToHospital() {
        UserContext.set(new UserContext.CurrentUserInfo(2L, "h1admin", "HOSPITAL_ADMIN", "ADMIN"));
        TenantContext.setHospitalId(1L);

        SysRole nursingDir = new SysRole();
        nursingDir.setId(3L);
        nursingDir.setRoleCode("NURSING_DIRECTOR");
        nursingDir.setRoleName("护理部 / 质控");
        nursingDir.setBuiltin(1);
        nursingDir.setHospitalId(0L);
        when(roleMapper.selectById(3L)).thenReturn(nursingDir);
        when(permissionMapper.selectCount(any(LambdaQueryWrapper.class))).thenReturn(2L);
        when(hospitalRolePermissionMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(Collections.emptyList());
        when(rolePermissionMapper.selectList(any(LambdaQueryWrapper.class))).thenReturn(Collections.emptyList());

        rbacService.saveRolePermissions(3L, Arrays.asList("dashboard:view", "patient:view"), 1L);

        // 写入医院独立覆盖表，不影响平台默认模板
        verify(hospitalRolePermissionMapper).delete(any(LambdaQueryWrapper.class));
        verify(hospitalRolePermissionMapper, times(2)).insert(any(SysHospitalRolePermission.class));
        verify(rolePermissionMapper, never()).delete(any(LambdaQueryWrapper.class));
        verify(rolePermissionMapper, never()).insert(any());
    }
}
