package com.nforce.onehr.service;

import com.nforce.onehr.entity.User;
import com.nforce.onehr.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/** What the finance Audit Log lists, and where the pending tax items notification leads. */
class FinanceAuditAndReminderTest {

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);

    @SuppressWarnings("unchecked")
    private String auditSql(UUID employee, String action) {
        new TaxConfigService(jdbc, null).auditLog(employee, action, 200);
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc).query(sql.capture(), any(RowMapper.class), any(Object[].class));
        return sql.getValue();
    }

    @Test
    void theLogCoversSettingsApprovalsAdminRegimesAndUnmaskedViews() {
        assertTrue(TaxConfigService.FINANCE_ACTIONS.containsAll(List.of("TAX_SETTINGS_UPDATED", "TAX_DECLARATION_APPROVAL",
                "TAX_REGIME_SET_BY_ADMIN", "USER_SENSITIVE_DATA_VIEWED")));
    }

    @Test
    void theDefaultListLeavesOutViews_whichWouldPushEveryChangeOffIt() {
        assertFalse(auditSql(null, "").contains("'TAX_FILING_DUE_DATE_SET','USER_SENSITIVE_DATA_VIEWED'"));
    }

    @Test
    void viewsAskedForAreLimitedToTheFinanceScreens() {
        String sql = auditSql(null, "USER_SENSITIVE_DATA_VIEWED");
        assertTrue(sql.contains(",'USER_SENSITIVE_DATA_VIEWED')"));
        assertTrue(sql.contains("a.after_state->>'source' IN ('Employee Finances','Financial Information report')"));
    }

    @Test
    void thePendingItemsNotificationOpensTheProofQueue() {
        TaxSettingsService settings = mock(TaxSettingsService.class);
        when(settings.get()).thenReturn(new TaxSettingsService.Settings(22, 30, null, false, false, true, true, true, true, 30, null, true));
        when(jdbc.queryForObject(anyString(), eq(Integer.class))).thenReturn(1);
        UserRepository users = mock(UserRepository.class);
        UUID admin = UUID.randomUUID();
        when(users.findActiveSuperAdmins()).thenReturn(List.of(User.builder().id(admin).email("sa@test.com").build()));
        NotificationService notifications = mock(NotificationService.class);

        new TaxReminderScheduler(settings, jdbc, users, notifications, mock(EmailService.class)).runOn(LocalDate.of(2026, 12, 10));

        verify(notifications).send(eq(admin), any(), any(), contains("1 declaration(s)"), eq("/finances?tab=proofs"));
    }
}
