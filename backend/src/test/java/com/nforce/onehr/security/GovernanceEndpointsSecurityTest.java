package com.nforce.onehr.security;

import com.nforce.onehr.controller.GovernanceController;
import com.nforce.onehr.exception.GlobalExceptionHandler;
import com.nforce.onehr.service.AccountOwnerService;
import com.nforce.onehr.service.GovernanceAdminService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.mockito.Mockito.mock;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

/**
 * Every governance endpoint (V346) through real method security: only the synthetic ACCOUNT_OWNER authority
 * opens it. A Super Admin holding every module permission — including roles and user management — gets 403.
 */
@SpringJUnitConfig(GovernanceEndpointsSecurityTest.Config.class)
class GovernanceEndpointsSecurityTest {

    @Configuration
    @EnableMethodSecurity
    static class Config {
        @Bean GovernanceController governanceController() {
            return new GovernanceController(mock(AccountOwnerService.class), mock(GovernanceAdminService.class));
        }
    }

    @Autowired GovernanceController controller;

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    private List<MockHttpServletRequestBuilder> endpoints() {
        String grant = "{\"userId\":\"" + UUID.randomUUID() + "\",\"module\":\"payroll\",\"action\":\"VIEW\",\"maxScope\":\"ALL\"}";
        String reason = "{\"reason\":\"because of reasons\",\"confirmHighRisk\":true}";
        return List.of(
                get("/api/governance/owners"),
                post("/api/governance/owners").contentType(MediaType.APPLICATION_JSON).content("{\"userId\":\"" + UUID.randomUUID() + "\"}"),
                post("/api/governance/owners/" + UUID.randomUUID() + "/remove").contentType(MediaType.APPLICATION_JSON).content(reason),
                get("/api/governance/fences"),
                put("/api/governance/fences/PAYROLL").contentType(MediaType.APPLICATION_JSON).content("{\"rules\":[]}"),
                post("/api/governance/fences").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Exits\",\"areas\":[\"mod.exit\"],\"reason\":\"because of reasons\",\"confirmHighRisk\":true}"),
                post("/api/governance/fences/PAYROLL/delete").contentType(MediaType.APPLICATION_JSON).content(reason),
                get("/api/governance/areas"),
                get("/api/governance/exemptions"),
                post("/api/governance/exemptions").contentType(MediaType.APPLICATION_JSON).content(grant),
                post("/api/governance/exemptions/" + UUID.randomUUID() + "/revoke").contentType(MediaType.APPLICATION_JSON).content(reason),
                get("/api/governance/delegations"),
                post("/api/governance/delegations").contentType(MediaType.APPLICATION_JSON).content(grant),
                post("/api/governance/delegations/" + UUID.randomUUID() + "/revoke").contentType(MediaType.APPLICATION_JSON).content(reason),
                get("/api/governance/events"),
                get("/api/governance/permissions"),
                get("/api/governance/users"));
    }

    private int status(MockHttpServletRequestBuilder req, String... authorities) throws Exception {
        SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken("someone@x.com", null, authorities));
        MockMvc mvc = MockMvcBuilders.standaloneSetup(controller).setControllerAdvice(new GlobalExceptionHandler()).build();
        return mvc.perform(req.principal(SecurityContextHolder.getContext().getAuthentication())).andReturn().getResponse().getStatus();
    }

    @Test
    void superAdminWithEveryPermission_isRefusedEveryGovernanceEndpoint() throws Exception {
        String[] everything = SeedMatrix.permissionService().coverage(List.of(SeedMatrix.role("SUPER_ADMIN"))).toArray(String[]::new);
        for (MockHttpServletRequestBuilder req : endpoints()) {
            assertEquals(403, status(req, everything), req.toString());
        }
    }

    @Test
    void anAccountOwner_getsThrough() throws Exception {
        for (MockHttpServletRequestBuilder req : endpoints()) {
            assertNotEquals(403, status(req, CustomUserDetailsService.ACCOUNT_OWNER_AUTHORITY), req.toString());
        }
    }
}
