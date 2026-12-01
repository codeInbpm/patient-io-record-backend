package com.patient.io.config;

import com.patient.io.common.ScopeContext;
import com.patient.io.common.UserContext;
import com.patient.io.service.AuditService;
import com.patient.io.service.RbacService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AdminPermissionInterceptorTest {

    private AdminPermissionInterceptor interceptor;
    private RbacService rbacService;
    private AuditService auditService;

    @BeforeEach
    void setUp() {
        interceptor = new AdminPermissionInterceptor();
        rbacService = mock(RbacService.class);
        auditService = mock(AuditService.class);
        ReflectionTestUtils.setField(interceptor, "rbacService", rbacService);
        ReflectionTestUtils.setField(interceptor, "auditService", auditService);
        when(rbacService.enforced()).thenReturn(true);
    }

    @AfterEach
    void tearDown() {
        UserContext.clear();
        ScopeContext.clear();
    }

    @Test
    void miniappTokenShouldBypassAdminRbacForClinicalEndpoints() throws Exception {
        // 小程序登录态：带 openid 且无后台 utype，userId 为 sys_user.id
        UserContext.set(new UserContext.CurrentUserInfo(8L, "o_test_openid", "NURSE", null));
        Set<String> partialPerms = new HashSet<>(Collections.singletonList("record:view"));
        when(rbacService.permissionsOf("NURSE", 8L)).thenReturn(partialPerms);

        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/v1/wards/list");
        req.setContextPath("/api");
        MockHttpServletResponse resp = new MockHttpServletResponse();

        assertTrue(interceptor.preHandle(req, resp, new Object()));
        assertEquals(200, resp.getStatus());
        verify(rbacService, never()).permissionsOf(anyString(), anyLong());
    }

    @Test
    void miniappTokenShouldBeBlockedOnAdminEndpoints() throws Exception {
        UserContext.set(new UserContext.CurrentUserInfo(8L, "o_test_openid", "NURSE", null));

        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/v1/admin/dashboard");
        req.setContextPath("/api");
        MockHttpServletResponse resp = new MockHttpServletResponse();

        assertFalse(interceptor.preHandle(req, resp, new Object()));
        assertEquals(403, resp.getStatus());
    }

    @Test
    void adminWebTokenStillEnforcesRbacPermissions() throws Exception {
        // 管理后台登录态：无 openid，utype=NURSE，且拥有部分权限但缺 dept:view
        UserContext.set(new UserContext.CurrentUserInfo(8L, null, "NURSE", "NURSE"));
        Set<String> partialPerms = new HashSet<>(Collections.singletonList("record:view"));
        when(rbacService.permissionsOf("NURSE", 8L)).thenReturn(partialPerms);

        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/v1/wards/list");
        req.setContextPath("/api");
        MockHttpServletResponse resp = new MockHttpServletResponse();

        assertFalse(interceptor.preHandle(req, resp, new Object()));
        assertEquals(403, resp.getStatus());
    }
}
