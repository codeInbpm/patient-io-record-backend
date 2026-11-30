package com.patient.io.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.patient.io.common.BusinessException;
import com.patient.io.common.UserContext;
import com.patient.io.entity.Nurse;
import com.patient.io.entity.SysUser;
import com.patient.io.mapper.NurseMapper;
import com.patient.io.mapper.NursePatientRelationMapper;
import com.patient.io.mapper.NurseScheduleMapper;
import com.patient.io.mapper.SysUserMapper;
import com.patient.io.mapper.SysUserRoleMapper;
import com.patient.io.service.AuditService;
import com.patient.io.service.RbacService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class NurseServiceDeleteTest {

    @Mock private NurseMapper nurseMapper;
    @Mock private SysUserMapper sysUserMapper;
    @Mock private NursePatientRelationMapper relationMapper;
    @Mock private NurseScheduleMapper nurseScheduleMapper;
    @Mock private SysUserRoleMapper sysUserRoleMapper;
    @Mock private RbacService rbacService;
    @Mock private AuditService auditService;

    @InjectMocks
    private NurseServiceImpl nurseService;

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    @Test
    void deleteNurse_cleansRelationsSchedulesRbacAndWechatBinding() {
        UserContext.set(new UserContext.CurrentUserInfo(1L, "admin", "HOSPITAL_ADMIN", "ADMIN"));

        Nurse careWorker = new Nurse();
        careWorker.setId(20L);
        careWorker.setJobNumber("YH138");
        careWorker.setRealName("石云");
        careWorker.setRole("CARE_WORKER");
        careWorker.setBoundUserId(500L);
        when(nurseMapper.selectById(20L)).thenReturn(careWorker);

        SysUser boundUser = new SysUser();
        boundUser.setId(500L);
        boundUser.setRole("NURSE");
        boundUser.setBindStatus(1);
        boundUser.setBindRefId(20L);
        when(sysUserMapper.selectById(500L)).thenReturn(boundUser);

        nurseService.deleteNurse(20L);

        assertEquals("NONE", boundUser.getRole());
        assertEquals(0, boundUser.getBindStatus());
        assertNull(boundUser.getBindRefId());
        verify(sysUserMapper).updateById(boundUser);
        verify(relationMapper).delete(any(LambdaQueryWrapper.class));
        verify(nurseScheduleMapper).delete(any(LambdaQueryWrapper.class));
        verify(sysUserRoleMapper).delete(any(LambdaQueryWrapper.class));
        verify(rbacService).evictUser("NURSE", 20L);
        verify(nurseMapper).deleteById(20L);
        verify(auditService).success(eq("NURSE_DELETE"), eq("NURSE_USER"), eq("20"), contains("YH138"));
    }

    @Test
    void deleteNurse_blocksDeletingHeadNurse() {
        UserContext.set(new UserContext.CurrentUserInfo(1L, "admin", "HOSPITAL_ADMIN", "ADMIN"));

        Nurse headNurse = new Nurse();
        headNurse.setId(1L);
        headNurse.setRole("HEAD_NURSE");
        when(nurseMapper.selectById(1L)).thenReturn(headNurse);

        assertThrows(BusinessException.class, () -> nurseService.deleteNurse(1L));
        verify(nurseMapper, never()).deleteById(any());
    }

    @Test
    void deleteNurse_blocksNonManagerRole() {
        UserContext.set(new UserContext.CurrentUserInfo(2L, "nurse", "NURSE", "NURSE"));

        BusinessException ex = assertThrows(BusinessException.class, () -> nurseService.deleteNurse(20L));
        assertEquals(403, ex.getCode());
    }
}
