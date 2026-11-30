package com.patient.io.controller;

import cn.hutool.crypto.SecureUtil;
import com.patient.io.common.BusinessException;
import com.patient.io.common.Result;
import com.patient.io.common.UserContext;
import com.patient.io.entity.SysAdminUser;
import com.patient.io.mapper.SysAdminUserMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
public class AdminAuthControllerTest {

    @Mock
    private SysAdminUserMapper adminUserMapper;

    @InjectMocks
    private AdminAuthController adminAuthController;

    @BeforeEach
    void setUp() {
        UserContext.set(new UserContext.CurrentUserInfo(1L, null, "SUPER_ADMIN"));
    }

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    @Test
    void testUpdatePasswordSuccess() {
        SysAdminUser user = new SysAdminUser();
        user.setId(1L);
        user.setUsername("admin");
        user.setPassword(SecureUtil.md5("123456"));

        when(adminUserMapper.selectById(1L)).thenReturn(user);

        AdminAuthController.UpdatePasswordRequest req = new AdminAuthController.UpdatePasswordRequest();
        req.setOldPassword("123456");
        req.setNewPassword("newPass666");

        Result<Void> result = adminAuthController.updatePassword(req);
        assertEquals(200, result.getCode());
        assertEquals(SecureUtil.md5("newPass666"), user.getPassword());
        verify(adminUserMapper).updateById(user);
    }

    @Test
    void testUpdatePasswordWithPlaintextOldPasswordSuccess() {
        SysAdminUser user = new SysAdminUser();
        user.setId(1L);
        user.setUsername("admin");
        user.setPassword("123456"); // 兼容旧版本明文存储

        when(adminUserMapper.selectById(1L)).thenReturn(user);

        AdminAuthController.UpdatePasswordRequest req = new AdminAuthController.UpdatePasswordRequest();
        req.setOldPassword("123456");
        req.setNewPassword("newPass666");

        Result<Void> result = adminAuthController.updatePassword(req);
        assertEquals(200, result.getCode());
        assertEquals(SecureUtil.md5("newPass666"), user.getPassword());
        verify(adminUserMapper).updateById(user);
    }

    @Test
    void testUpdatePasswordWrongOldPassword() {
        SysAdminUser user = new SysAdminUser();
        user.setId(1L);
        user.setUsername("admin");
        user.setPassword(SecureUtil.md5("123456"));

        when(adminUserMapper.selectById(1L)).thenReturn(user);

        AdminAuthController.UpdatePasswordRequest req = new AdminAuthController.UpdatePasswordRequest();
        req.setOldPassword("wrong_old");
        req.setNewPassword("newPass666");

        BusinessException ex = assertThrows(BusinessException.class, () -> adminAuthController.updatePassword(req));
        assertEquals("原密码错误", ex.getMessage());
    }

    @Test
    void testUpdatePasswordTooShort() {
        AdminAuthController.UpdatePasswordRequest req = new AdminAuthController.UpdatePasswordRequest();
        req.setOldPassword("123456");
        req.setNewPassword("123");

        BusinessException ex = assertThrows(BusinessException.class, () -> adminAuthController.updatePassword(req));
        assertEquals("新密码长度不能少于6位", ex.getMessage());
    }

    @Test
    void testUpdatePasswordSameAsOld() {
        AdminAuthController.UpdatePasswordRequest req = new AdminAuthController.UpdatePasswordRequest();
        req.setOldPassword("123456");
        req.setNewPassword("123456");

        BusinessException ex = assertThrows(BusinessException.class, () -> adminAuthController.updatePassword(req));
        assertEquals("新密码不能与原密码相同", ex.getMessage());
    }

    @Test
    void testUpdatePasswordInvalidRole() {
        UserContext.set(new UserContext.CurrentUserInfo(1L, null, "PATIENT"));

        AdminAuthController.UpdatePasswordRequest req = new AdminAuthController.UpdatePasswordRequest();
        req.setOldPassword("123456");
        req.setNewPassword("newPass666");

        BusinessException ex = assertThrows(BusinessException.class, () -> adminAuthController.updatePassword(req));
        assertEquals("当前账号角色不支持在此修改密码", ex.getMessage());
    }
}
