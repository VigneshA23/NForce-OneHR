package com.nforce.onehr.ai.data;

import com.nforce.onehr.ai.SeedAuthorities;
import com.nforce.onehr.ai.contract.AssistantRequestContext;
import com.nforce.onehr.ai.contract.AudienceBucket;
import com.nforce.onehr.dto.allocation.MyAllocationResponse;
import com.nforce.onehr.dto.compoff.CompOffDtos;
import com.nforce.onehr.dto.exit.ExitDtos;
import com.nforce.onehr.dto.probation.ProbationDtos;
import com.nforce.onehr.entity.Employee;
import com.nforce.onehr.entity.ProjectStatus;
import com.nforce.onehr.entity.User;
import com.nforce.onehr.repository.EmployeeRepository;
import com.nforce.onehr.service.CompOffService;
import com.nforce.onehr.service.EmployeeService;
import com.nforce.onehr.service.ExitService;
import com.nforce.onehr.service.MyAllocationService;
import com.nforce.onehr.service.ProbationService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

/** Exit, Comp-Off, allocation and probation live data: right figures, right callers, nothing sensitive. */
class ExitCompOffAllocationProvidersTest {

    private static final String EMAIL = "someone@example.com";
    private static final LocalDate LWD = LocalDate.of(2031, 3, 14);

    private final ExitService exitService = mock(ExitService.class);
    private final CompOffService compOffService = mock(CompOffService.class);
    private final MyAllocationService allocationService = mock(MyAllocationService.class);
    private final ProbationService probationService = mock(ProbationService.class);

    private static AssistantRequestContext as(AudienceBucket... buckets) {
        return AssistantRequestContext.builder().userId(UUID.randomUUID()).actorEmail(EMAIL)
                .audiences(Set.of(buckets)).authorities(SeedAuthorities.of(buckets)).build();
    }

    /** Every free-text and money field carries a SECRET marker, so leaking any one of them fails the test. */
    private static ExitDtos.ExitCaseDto exitCase(String name, String status, LocalDate finalLwd, String withdrawal) {
        return new ExitDtos.ExitCaseDto(UUID.randomUUID(), UUID.randomUUID(), "E1", name, "Sales",
                "Manager One", status, "RESIGNATION", "SECRET-category", "SECRET-reason", "SECRET-code",
                LocalDate.of(2031, 1, 14), false, 60, LocalDate.of(2031, 3, 15), LocalDate.of(2031, 3, 1),
                null, finalLwd, false, 0,
                "SECRET-email", "SECRET-phone", "SECRET-letter",
                "SECRET-decision", "SECRET-manager-comment", false, "SECRET-recommendation",
                "SECRET-hr-comment", "SECRET-shortfall", false,
                withdrawal, "SECRET-withdrawal", "SECRET-wd-manager", "SECRET-wd-hr",
                List.of(), 3, 1, null, null, false, false, false, null,
                List.of(), true, "SECRET-hold", null, "SECRET-release", null, null, false);
    }

    private static ExitDtos.ClearanceTaskDto task(String title, String status, boolean overdue) {
        return new ExitDtos.ClearanceTaskDto(UUID.randomUUID(), "IT", title, status, null, "Owner", LocalDate.of(2031, 3, 10),
                overdue, "SECRET-remarks", new BigDecimal("98765"), false);
    }

    @Test
    @DisplayName("my exit: status, last working day and pending clearance, never reasons, comments or dues")
    void myExitShowsProgressOnly() {
        when(exitService.mine(EMAIL)).thenReturn(new ExitDtos.MyExit(new ExitDtos.ExitCaseDetail(
                exitCase("Asha", "APPROVED", LWD, "PENDING_HR"), List.of(),
                List.of(task("Return laptop", "PENDING", true), task("Close mail account", "CLEARED", false),
                        task("Settle advances", "DUES_FOUND", false)), List.of()), List.of(), false, null));

        String out = new ExitDataProviders.MyExitStatus(exitService).fetch(as(AudienceBucket.EMPLOYEE)).orElseThrow();

        assertThat(out).contains("Approved").contains("last working day 2031-03-14").contains("withdrawal awaiting HR approval")
                .contains("clearance 1 of 3 cleared").contains("still pending: 1 of 3")
                .contains("Return laptop, due 2031-03-10 (overdue)");
        assertThat(out).doesNotContain("SECRET").doesNotContain("98765").doesNotContain("Close mail account");
        verify(exitService).mine(EMAIL);
        verifyNoMoreInteractions(exitService);
    }

    @Test
    @DisplayName("my exit: a last working day HR has not confirmed is labelled as not confirmed")
    void unconfirmedLastWorkingDayIsLabelled() {
        when(exitService.mine(EMAIL)).thenReturn(new ExitDtos.MyExit(new ExitDtos.ExitCaseDetail(
                exitCase("Asha", "PENDING_MANAGER", null, "NONE"), List.of(), List.of(), List.of()), List.of(), false, null));

        assertThat(new ExitDataProviders.MyExitStatus(exitService).fetch(as(AudienceBucket.EMPLOYEE)).orElseThrow())
                .contains("Pending Manager Approval").contains("expected last working day 2031-03-01 (not yet confirmed by HR)");
    }

    @Test
    @DisplayName("my exit: no request is stated, not left blank")
    void noExitRequestIsStated() {
        when(exitService.mine(EMAIL)).thenReturn(new ExitDtos.MyExit(null, List.of(), true, null));
        assertThat(new ExitDataProviders.MyExitStatus(exitService).fetch(as(AudienceBucket.EMPLOYEE)))
                .contains("You have no exit request, now or in the past.");
    }

    @Test
    @DisplayName("team exits: a manager sees names, status and dates only; an employee cannot run it")
    void teamExitsAreForManagers() {
        var provider = new ExitDataProviders.TeamExits(exitService);
        when(exitService.team(EMAIL)).thenReturn(List.of(exitCase("Bala", "PENDING_HR", null, "NONE")));

        assertThat(provider.fetch(as(AudienceBucket.MANAGER)).orElseThrow())
                .contains("1 exit request(s) in your team").contains("Bala: Pending HR Approval").doesNotContain("SECRET");
        assertThat(AssistantDataService.mayRun(provider, as(AudienceBucket.EMPLOYEE))).isFalse();
        assertThat(AssistantDataService.mayRun(provider, as(AudienceBucket.EMPLOYEE, AudienceBucket.MANAGER))).isTrue();
    }

    @Test
    @DisplayName("organisation exits: counts, and only for holders of the Exit Cases permission")
    void orgExitCounts() {
        var provider = new ExitDataProviders.OrgExitSummary(exitService);
        when(exitService.dashboard()).thenReturn(new ExitDtos.Dashboard(9, 2, 1, 3, 3, 1, 4, Map.of()));

        assertThat(provider.fetch(as(AudienceBucket.HR)).orElseThrow())
                .contains("Active exit cases: 9").contains("2 pending manager approval (1 of them escalated)")
                .contains("3 pending HR approval").contains("awaiting a decision: 4");
        assertThat(AssistantDataService.mayRun(provider, as(AudienceBucket.EMPLOYEE, AudienceBucket.MANAGER))).isFalse();
        assertThat(AssistantDataService.mayRun(provider, as(AudienceBucket.HR))).isTrue();
    }

    private static CompOffDtos.MyCompOff compOff(boolean enabled, CompOffDtos.CreditDto... credits) {
        return new CompOffDtos.MyCompOff(new CompOffDtos.PolicyDto(true, enabled, true),
                new CompOffDtos.BalanceDto(new BigDecimal("2.0"), new BigDecimal("1.50"), new BigDecimal("0.5"),
                        BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO), List.of(), List.of(credits), List.of());
    }

    @Test
    @DisplayName("comp-off: balance and credits, without adjustment reasons or review comments")
    void compOffBalance() {
        when(compOffService.mine(EMAIL)).thenReturn(compOff(true, new CompOffDtos.CreditDto(UUID.randomUUID(), UUID.randomUUID(),
                "E1", "Asha", "Sales", "EARNED", LocalDate.of(2031, 1, 4), BigDecimal.ONE, BigDecimal.ZERO, BigDecimal.ZERO,
                BigDecimal.ZERO, new BigDecimal("1.0"), "AVAILABLE", LocalDate.of(2031, 1, 5), LocalDate.of(2031, 4, 5),
                "SECRET-reason", "SECRET-comment")));

        String out = new CompOffDataProviders.MyCompOffBalance(compOffService).fetch(as(AudienceBucket.EMPLOYEE)).orElseThrow();

        assertThat(out).contains("1.5 day(s) available").contains("0.5 used").contains("0 pending approval")
                .contains("worked 2031-01-04: 1 day(s), available, 1 remaining, expires 2031-04-05").doesNotContain("SECRET");
    }

    @Test
    @DisplayName("comp-off: a switched-off policy is said, not reported as a zero balance alone")
    void compOffSwitchedOff() {
        when(compOffService.mine(EMAIL)).thenReturn(compOff(false));
        assertThat(new CompOffDataProviders.MyCompOffBalance(compOffService).fetch(as(AudienceBucket.EMPLOYEE)).orElseThrow())
                .contains("not switched on");
    }

    @Test
    @DisplayName("allocations: each project with capacity and dates; none is stated")
    void myAllocations() {
        var provider = new AllocationDataProviders.MyProjectAllocations(allocationService);
        when(allocationService.myCurrentAndUpcoming(EMAIL)).thenReturn(List.of(MyAllocationResponse.builder()
                .projectName("Apollo").clientName("Acme").capacityPercent(50).startDate(LocalDate.of(2031, 1, 1))
                .endDate(LWD).projectStatus(ProjectStatus.ON_HOLD).status(MyAllocationResponse.Status.CURRENT).build()));
        assertThat(provider.fetch(as(AudienceBucket.EMPLOYEE)).orElseThrow())
                .contains("Apollo (client Acme): current, 50% capacity, 2031-01-01 to 2031-03-14, project on hold");

        when(allocationService.myCurrentAndUpcoming(EMAIL)).thenReturn(List.of());
        assertThat(provider.fetch(as(AudienceBucket.EMPLOYEE))).contains("You have no current or upcoming project allocation.");
    }

    @Test
    @DisplayName("probation summary: counts and whose ends soon, for HR but not a manager or employee")
    void probationSummary() {
        var provider = new ProbationDataProviders.ProbationSummary(probationService);
        when(probationService.list("ENDING_SOON")).thenReturn(new ProbationDtos.ListResponse(List.of(
                new ProbationDtos.ProbationRow(UUID.randomUUID(), "E1", "Asha", "Sales", "Exec", "Full-time", "Manager One",
                        LocalDate.of(2030, 9, 15), LWD, null, 0, "ON_PROBATION", 5)),
                new ProbationDtos.Stats(7, 1, 2, 3, 4)));

        assertThat(provider.fetch(as(AudienceBucket.HR)).orElseThrow())
                .contains("On probation: 7. Ending soon: 1. Overdue for a decision: 2.").contains("Asha: ends 2031-03-14");
        assertThat(AssistantDataService.mayRun(provider, as(AudienceBucket.EMPLOYEE, AudienceBucket.MANAGER))).isFalse();
        assertThat(AssistantDataService.mayRun(provider, as(AudienceBucket.HR))).isTrue();
    }

    @Test
    @DisplayName("my profile states the probation status in words, so the model never derives it from dates")
    void profileStatesProbationStatus() {
        EmployeeRepository employees = mock(EmployeeRepository.class);
        Employee me = new Employee();
        me.setUser(new User());
        me.setProbationEndDate(LocalDate.now().plusMonths(1));
        when(employees.findByUser_Email(EMAIL)).thenReturn(Optional.of(me));

        var provider = new PeopleDataProviders.MyProfile(employees, mock(EmployeeService.class));
        assertThat(provider.fetch(as(AudienceBucket.EMPLOYEE)).orElseThrow()).contains("Probation status: on probation");

        me.setProbationEndDate(null);
        assertThat(provider.fetch(as(AudienceBucket.EMPLOYEE)).orElseThrow()).contains("Probation status: no probation period on record");
    }
}
