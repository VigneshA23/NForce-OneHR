package com.nforce.onehr.service;

import com.nforce.onehr.security.EffectivePermissionService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/** Previous income: a submission reaches the people who can approve it, and an approval reaches the employee. */
class PreviousIncomeServiceTest {

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final NotificationService notifications = mock(NotificationService.class);
    private final EffectivePermissionService permissions = mock(EffectivePermissionService.class);
    private final PreviousIncomeService service = new PreviousIncomeService(jdbc, mock(AuditService.class), notifications, permissions);

    private final UUID employee = UUID.randomUUID();
    private final UUID reviewer = UUID.randomUUID();
    private final List<PreviousIncomeService.RowInput> april = List.of(
            new PreviousIncomeService.RowInput("2026-04", Collections.nCopies(PreviousIncomeService.COLS.size(), BigDecimal.TEN)));

    @BeforeEach
    void setUp() {
        when(jdbc.queryForList(contains("joining_date"), eq(LocalDate.class), any())).thenReturn(List.of(LocalDate.of(2026, 6, 10)));
        when(jdbc.queryForList(contains("full_name"), eq(String.class), any())).thenReturn(List.of("Pat Employee"));
        when(permissions.activeUserIdsWithAuthority("finance", "CONFIGURE", "ALL")).thenReturn(Set.of(reviewer, employee));
    }

    @Test
    void aSubmissionNotifiesTheReviewers_butNeverTheEmployeeThemselves() {
        service.save(employee, 2026, april, employee, false);

        verify(notifications).send(eq(reviewer), any(), any(), contains("Pat Employee"), eq("/finances/" + employee + "?view=previous"));
        verifyNoMoreInteractions(notifications);
    }

    @Test
    void anAdminsOwnEntry_isApprovedAlready_soNobodyIsAskedToReviewIt() {
        service.save(employee, 2026, april, reviewer, true);

        verifyNoInteractions(notifications);
    }

    @Test
    void approvingTellsTheEmployee_onlyWhenSomethingWasPending() {
        service.approve(employee, 2026, reviewer);
        verifyNoInteractions(notifications); // nothing was pending

        when(jdbc.update(contains("SET status = 'APPROVED'"), ArgumentMatchers.<Object>any(), any(), any())).thenReturn(2);
        service.approve(employee, 2026, reviewer);
        verify(notifications).send(eq(employee), any(), any(), contains("2 months"), eq("/myfinances/tax/previous-income"));
    }
}
