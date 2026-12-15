package com.nforce.onehr.service;

import com.nforce.onehr.dto.payroll.PayrollRunStepResponse;
import com.nforce.onehr.entity.*;
import com.nforce.onehr.repository.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/** PRK-02: completion tracking for the run's six input steps. */
@ExtendWith(MockitoExtension.class)
class PayrollRunStepServiceTest {

    @Mock private PayrollRunStepRepository stepRepository;
    @Mock private PayrollRunRepository runRepository;
    @Mock private EmployeeRepository employeeRepository;
    @Mock private UserRepository userRepository;
    @Mock private PayrollRunEventService eventService;
    @Mock private AuditService auditService;

    private PayrollRunStepService service;
    private final UUID runId = UUID.randomUUID();
    private final UUID actorId = UUID.randomUUID();
    private final String actorEmail = "hr@test.com";
    private final List<PayrollRunStep> saved = new ArrayList<>();

    @BeforeEach
    void setUp() {
        service = new PayrollRunStepService(stepRepository, runRepository, employeeRepository, userRepository, eventService, auditService);
        lenient().when(runRepository.findById(runId)).thenReturn(Optional.of(PayrollRun.builder().id(runId).status(PayrollRunStatus.PROCESSED).build()));
        lenient().when(userRepository.findByEmail(actorEmail)).thenReturn(Optional.of(User.builder().id(actorId).email(actorEmail).build()));
        lenient().when(stepRepository.save(any(PayrollRunStep.class))).thenAnswer(inv -> { PayrollRunStep s = inv.getArgument(0); saved.add(s); return s; });
        lenient().when(stepRepository.findByPayrollRunId(runId)).thenReturn(List.of());
        lenient().when(employeeRepository.findAllById(any())).thenReturn(List.of());
        lenient().when(userRepository.findAllById(any())).thenReturn(List.of());
    }

    @Test
    void list_noChangesYet_returnsTheSixStepsInOrder_allNotStarted() {
        List<PayrollRunStepResponse> steps = service.list(runId);

        assertEquals(List.of("LEAVE_ATTENDANCE", "JOINERS_EXITS", "BONUS_REVISIONS_OT", "REIMBURSEMENT_ADHOC", "HOLDS_ARREARS", "OVERRIDE"),
                steps.stream().map(PayrollRunStepResponse::getStepKey).toList());
        assertTrue(steps.stream().allMatch(s -> PayrollRunStep.NOT_STARTED.equals(s.getStatus()) && s.getLastChangedAt() == null));
    }

    @Test
    void touch_firstChange_createsTheStepInProgressWithWhoAndWhen() {
        service.touch(runId, PayrollRunStep.OVERRIDE, actorId);

        PayrollRunStep step = saved.get(0);
        assertEquals(PayrollRunStep.IN_PROGRESS, step.getStatus());
        assertEquals(actorId, step.getLastChangedBy());
        assertNotNull(step.getLastChangedAt());
    }

    @Test
    void touch_afterCompletion_setsTheStepBackToInProgress() {
        PayrollRunStep done = PayrollRunStep.builder().payrollRunId(runId).stepKey(PayrollRunStep.HOLDS_ARREARS)
                .status(PayrollRunStep.COMPLETED).completedAt(java.time.LocalDateTime.now()).completedBy(actorId).build();
        when(stepRepository.findByPayrollRunIdAndStepKey(runId, PayrollRunStep.HOLDS_ARREARS)).thenReturn(Optional.of(done));

        service.touch(runId, PayrollRunStep.HOLDS_ARREARS, actorId);

        assertEquals(PayrollRunStep.IN_PROGRESS, done.getStatus());
        assertNull(done.getCompletedAt());
        assertNull(done.getCompletedBy());
    }

    @Test
    void touch_unknownStep_rejected() {
        assertThrows(IllegalArgumentException.class, () -> service.touch(runId, "PAYSLIPS", actorId));
    }

    @Test
    void complete_marksCompletedAndLogsActivityAndAudit() {
        service.complete(runId, PayrollRunStep.LEAVE_ATTENDANCE, actorEmail);

        PayrollRunStep step = saved.get(0);
        assertEquals(PayrollRunStep.COMPLETED, step.getStatus());
        assertEquals(actorId, step.getCompletedBy());
        verify(eventService).record(eq(runId), eq(PayrollRunEvent.STEP_COMPLETED), eq(actorId), eq("Leave, Attendance & Payable Units"));
        verify(auditService).log(eq(actorId), eq("PAYROLL_RUN_STEP_COMPLETED"), eq(runId), any(), any());
    }

    @Test
    void complete_lockedRun_rejected() {
        when(runRepository.findById(runId)).thenReturn(Optional.of(PayrollRun.builder().id(runId).status(PayrollRunStatus.LOCKED).build()));

        assertThrows(IllegalStateException.class, () -> service.complete(runId, PayrollRunStep.OVERRIDE, actorEmail));
        verify(stepRepository, never()).save(any());
    }

    @Test
    void touchAs_lockedRun_rejected() {
        when(runRepository.findById(runId)).thenReturn(Optional.of(PayrollRun.builder().id(runId).status(PayrollRunStatus.LOCKED).build()));

        assertThrows(IllegalStateException.class, () -> service.touchAs(runId, PayrollRunStep.OVERRIDE, actorEmail));
    }
}
