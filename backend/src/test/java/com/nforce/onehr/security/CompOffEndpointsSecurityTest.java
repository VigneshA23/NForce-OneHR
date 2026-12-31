package com.nforce.onehr.security;

import com.nforce.onehr.controller.CompOffController;
import com.nforce.onehr.exception.GlobalExceptionHandler;
import com.nforce.onehr.service.CompOffPolicyService;
import com.nforce.onehr.service.CompOffReportService;
import com.nforce.onehr.service.CompOffService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.springframework.http.HttpMethod.GET;
import static org.springframework.http.HttpMethod.POST;
import static org.springframework.http.HttpMethod.PUT;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

/**
 * Comp-Off through real method security: deciding credits follows leave approval; policy, rules, detection and
 * adjustments follow Compensation Policy. The Roles permission these used to borrow opens none of them.
 */
@SpringJUnitConfig(CompOffEndpointsSecurityTest.Config.class)
class CompOffEndpointsSecurityTest {

    @Configuration
    @EnableMethodSecurity
    static class Config {
        @Bean CompOffController compOffController() {
            return new CompOffController(mock(CompOffService.class), mock(CompOffPolicyService.class), mock(CompOffReportService.class));
        }
    }

    @Autowired CompOffController controller;

    private static final String ID = "11111111-1111-1111-1111-111111111111";
    private static final String APPROVE = "leave:APPROVE:TEAM";
    private static final String POLICY = "compensation_policy:CONFIGURE:ALL";
    private static final String ROLES = "roles:VIEW:ALL";

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void creditsAreDecidedWithLeaveApproval_notWithTheRolesPermission() throws Exception {
        String approve = "{\"decision\":\"APPROVE\"}";
        assertEquals(200, call("GET", "/api/comp-off/approvals", null, APPROVE));
        assertEquals(200, call("POST", "/api/comp-off/credits/" + ID + "/decision", approve, APPROVE));
        assertEquals(403, call("GET", "/api/comp-off/approvals", null, ROLES));
        assertEquals(403, call("POST", "/api/comp-off/credits/" + ID + "/decision", approve, ROLES, "leave:VIEW:TEAM"));
    }

    @Test
    void policyDetectionAndAdjustmentsNeedCompensationPolicy_whichLeaveApproversDoNotHave() throws Exception {
        Map<String, String> calls = Map.of(
                "POST /api/comp-off/detect", "{\"from\":\"2026-12-01\",\"to\":\"2026-12-02\"}",
                "POST /api/comp-off/adjustments", "{\"employeeUserId\":\"" + ID + "\",\"days\":1,\"reason\":\"x\"}",
                "PUT /api/comp-off/policy", "{\"overtimeEnabled\":true,\"compOffEnabled\":true}",
                "GET /api/comp-off/employees", "");
        for (var c : calls.entrySet()) {
            String[] p = c.getKey().split(" ");
            String body = c.getValue().isEmpty() ? null : c.getValue();
            assertEquals(200, call(p[0], p[1], body, POLICY), c.getKey());
            assertEquals(403, call(p[0], p[1], body, ROLES, "leave:APPROVE:ALL", "leave:VIEW:ALL", "leave:ADJUST:ALL"), c.getKey());
        }
    }

    @Test
    void seededRoles_managersAndHrDecideCredits_onlySuperAdminChangesThePolicy() {
        EffectivePermissionService seed = SeedMatrix.permissionService();
        for (String role : List.of("MANAGER", "HR_ADMIN", "SUPER_ADMIN")) {
            Set<String> c = seed.coverage(List.of(SeedMatrix.role(role)));
            assertTrue(c.contains(APPROVE), role);
            assertEquals("SUPER_ADMIN".equals(role), c.contains(POLICY), role);
        }
        assertFalse(seed.coverage(List.of(SeedMatrix.role("EMPLOYEE"))).contains(APPROVE));
    }

    private int call(String method, String path, String body, String... authorities) throws Exception {
        Authentication auth = new TestingAuthenticationToken("user@test.com", null, authorities);
        SecurityContextHolder.getContext().setAuthentication(auth);
        MockMvc mvc = MockMvcBuilders.standaloneSetup(controller).setControllerAdvice(new GlobalExceptionHandler()).build();
        MockHttpServletRequestBuilder req = request("GET".equals(method) ? GET : "PUT".equals(method) ? PUT : POST, path).principal(auth);
        if (body != null) req.contentType(MediaType.APPLICATION_JSON).content(body);
        return mvc.perform(req).andReturn().getResponse().getStatus();
    }
}
