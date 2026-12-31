package com.nforce.onehr.service.revert;

import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Arrays;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class RevertAccessTest {

    private final RevertAccess access = new RevertAccess();

    private static Authentication as(String... authorities) {
        return new UsernamePasswordAuthenticationToken("u", "p",
                Arrays.stream(authorities).map(SimpleGrantedAuthority::new).toList());
    }

    @Test
    void revertNeedsThatModulesRevertPermission_notEditOrDelete() {
        assertThat(access.allows(as("leave:REVERT:ALL"), "leave")).isTrue();
        assertThat(access.allows(as("leave:REVERT:ALL"), "expenses")).isFalse();
        assertThat(access.allows(as("leave:APPROVE:ALL", "leave:ADJUST:ALL", "employees:EDIT:ALL", "policies:DELETE:ALL"), "leave")).isFalse();
        assertThat(access.allows(as("policies:DELETE:ALL"), "policies")).isFalse();
        assertThat(access.allows(as("payroll:REVERT:ALL"), "payroll")).isFalse();   // not a revert module
        assertThat(access.allows(null, "leave")).isFalse();
    }

    @Test
    void historyIsForAuditViewersAndRevertHolders() {
        assertThat(access.canViewHistory(as("audit_security:VIEW:ALL"))).isTrue();
        assertThat(access.canViewHistory(as("approvals:REVERT:ALL"))).isTrue();
        assertThat(access.canViewHistory(as("leave:VIEW:ALL", "employees:EDIT:ALL"))).isFalse();
    }

    @Test
    void statesCompareAfterTheJsonRoundTrip() {
        UUID id = UUID.randomUUID();
        Instant at = Instant.parse("2026-12-01T10:15:30Z");
        Map<String, Object> stored = RevertStates.read(RevertStates.write(RevertStates.state("id", id, "at", at, "days", 1.5, "note", null)));
        Map<String, Object> current = RevertStates.state("id", id, "at", at, "days", new BigDecimal("1.50"), "note", null);
        assertThat(RevertStates.differingFields(stored, current)).isEmpty();
        assertThat(RevertStates.differingFields(stored, RevertStates.state("id", id, "at", at, "days", 2, "note", "x")))
                .containsExactly("days", "note");
        assertThat(RevertStates.humanize("managerUserId")).isEqualTo("Manager user id");
    }
}
