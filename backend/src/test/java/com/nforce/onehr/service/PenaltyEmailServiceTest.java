package com.nforce.onehr.service;

import com.nforce.onehr.dto.EmployeeResponse;
import com.nforce.onehr.entity.AttendancePenalty;
import com.nforce.onehr.entity.AttendancePenaltyStatus;
import com.nforce.onehr.entity.Employee;
import com.nforce.onehr.entity.ExceptionType;
import com.nforce.onehr.entity.User;
import com.nforce.onehr.repository.AttendancePenaltyRepository;
import com.nforce.onehr.repository.EmployeeRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.PlatformTransactionManager;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PenaltyEmailServiceTest {

    @Mock private AttendancePenaltyRepository attendancePenaltyRepository;
    @Mock private EmployeeRepository employeeRepository;
    @Mock private EmployeeService employeeService;
    @Mock private EmailService emailService;
    @Mock private PlatformTransactionManager transactionManager;

    private PenaltyEmailService service;
    private final UUID employeeId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        service = new PenaltyEmailService(attendancePenaltyRepository, employeeRepository, employeeService, emailService,
                transactionManager);
    }

    private AttendancePenalty penalty(LocalDate date) {
        return AttendancePenalty.builder().id(UUID.randomUUID()).employeeUserId(employeeId).incidentDate(date)
                .discrepancyType(ExceptionType.NO_ATTENDANCE).status(AttendancePenaltyStatus.PENDING_REVIEW)
                .deductionDays(BigDecimal.ONE).lopDays(BigDecimal.ONE).build();
    }

    private void given(List<AttendancePenalty> pending) {
        when(attendancePenaltyRepository.findByNotifiedAtIsNullAndStatusAndCreatedAtGreaterThanEqualOrderByIncidentDateAsc(
                eq(AttendancePenaltyStatus.PENDING_REVIEW), any())).thenReturn(pending);
        if (!pending.isEmpty()) {
            Employee employee = Employee.builder().userId(employeeId).fullName("Jane Doe")
                    .user(User.builder().id(employeeId).email("jane@test.com").build()).build();
            when(employeeRepository.findById(employeeId)).thenReturn(Optional.of(employee));
            EmployeeResponse.ManagerRef manager = EmployeeResponse.ManagerRef.builder().email("manager@test.com").build();
            when(employeeService.findCurrentManagersBulk(any())).thenReturn(Map.of(employeeId, manager));
        }
    }

    @Test
    void onePenalty_sendsTheUsualSingleEmail_andMarksItNotified() {
        AttendancePenalty p = penalty(LocalDate.of(2026, 12, 8));
        given(List.of(p));
        when(emailService.sendPenaltyEmail(any(), any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(CompletableFuture.completedFuture(true));

        service.sendPending();

        verify(emailService).sendPenaltyEmail(eq("jane@test.com"), eq("manager@test.com"), eq("Jane Doe"),
                eq(p.getIncidentDate()), eq("No attendance"), any(), any(), any());
        verify(emailService, never()).sendPenaltySummaryEmail(any(), any(), any(), any());
        verify(attendancePenaltyRepository).markNotified(eq(List.of(p.getId())), any());
    }

    @Test
    void severalPenalties_oneSummaryEmailForTheEmployee() {
        AttendancePenalty a = penalty(LocalDate.of(2026, 11, 24));
        AttendancePenalty b = penalty(LocalDate.of(2026, 11, 25));
        given(List.of(a, b));
        when(emailService.sendPenaltySummaryEmail(any(), any(), any(), any()))
                .thenReturn(CompletableFuture.completedFuture(true));

        service.sendPending();

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<EmailService.PenaltyLine>> lines = ArgumentCaptor.forClass(List.class);
        verify(emailService).sendPenaltySummaryEmail(eq("jane@test.com"), eq("manager@test.com"), eq("Jane Doe"), lines.capture());
        assertEquals(List.of(a.getIncidentDate(), b.getIncidentDate()),
                lines.getValue().stream().map(EmailService.PenaltyLine::date).toList());
        verify(emailService, never()).sendPenaltyEmail(any(), any(), any(), any(), any(), any(), any(), any());
        verify(attendancePenaltyRepository).markNotified(eq(List.of(a.getId(), b.getId())), any());
    }

    @Test
    void refusedSend_staysUnnotified_forTheNextRun() {
        given(List.of(penalty(LocalDate.of(2026, 12, 8))));
        when(emailService.sendPenaltyEmail(any(), any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(CompletableFuture.completedFuture(false));

        service.sendPending();

        verify(attendancePenaltyRepository, never()).markNotified(anyCollection(), any());
    }

    @Test
    void nothingPending_sendsNothing() {
        given(List.of());

        service.sendPending();

        verifyNoInteractions(emailService);
    }
}
