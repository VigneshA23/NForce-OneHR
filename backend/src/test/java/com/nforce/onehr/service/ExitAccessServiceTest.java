package com.nforce.onehr.service;

import com.nforce.onehr.entity.*;
import com.nforce.onehr.repository.*;
import com.nforce.onehr.security.EffectivePermissionService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.PlatformTransactionManager;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/** US-E13: the end-of-LWD exit, reassignment, and the account being deactivated. */
@ExtendWith(MockitoExtension.class)
class ExitAccessServiceTest {

    @Mock private ExitCaseRepository caseRepository;
    @Mock private ExitEventRepository eventRepository;
    @Mock private EmployeeRepository employeeRepository;
    @Mock private UserRepository userRepository;
    @Mock private EmployeeManagerHistoryRepository historyRepository;
    @Mock private LeaveRequestApprovalRepository leaveApprovalRepository;
    @Mock private NotificationService notificationService;
    @Mock private EffectivePermissionService permissionService;
    @Mock private AuditService auditService;
    @Mock private PlatformTransactionManager transactionManager;
    @Mock private LeaveCancellationService leaveCancellationService;
    @InjectMocks private ExitAccessService service;

    private final UUID empId = UUID.randomUUID();
    private final UUID mgrId = UUID.randomUUID();
    private final UUID hrId = UUID.randomUUID();
    private ExitCase exit;
    private Employee emp;
    private User user;

    @BeforeEach
    void setUp() {
        exit = ExitCase.builder().id(UUID.randomUUID()).employeeUserId(empId).status(ExitCase.CLEARANCE_COMPLETED)
                .finalLwd(LocalDate.now()).build();
        emp = Employee.builder().userId(empId).fullName("Asha Rao").build();
        user = User.builder().id(empId).email("asha@x.com").tokenVersion(3).build();
        lenient().when(caseRepository.findById(exit.getId())).thenReturn(Optional.of(exit));
        lenient().when(employeeRepository.findById(empId)).thenReturn(Optional.of(emp));
        lenient().when(userRepository.findById(empId)).thenReturn(Optional.of(user));
        lenient().when(historyRepository.findByEmployeeUserIdAndEffectiveToIsNull(empId))
                .thenReturn(Optional.of(EmployeeManagerHistory.builder().employeeUserId(empId).managerUserId(mgrId).build()));
        lenient().when(permissionService.activeUserIdsWithAuthority("exit_management", "APPROVE", "ALL")).thenReturn(Set.of(hrId));
    }

    @Test
    void exit_marksExitedEndsSessionsAndClosesAFullyClearedCase() {
        service.exit(exit.getId());
        assertNotNull(emp.getExitedAt());
        assertFalse(user.isActive(), "an exited employee can no longer sign in");
        assertEquals(4, user.getTokenVersion(), "bumping the token version ends every active session");
        assertEquals("EXITED", user.getTokenVersionReason());
        assertEquals(ExitCase.COMPLETED, exit.getStatus());
        assertNotNull(exit.getExitedAt());
        verify(notificationService).send(eq(hrId), eq("EXIT_EMPLOYEE_EXITED"), any(), any(), any());
    }

    @Test
    void exit_withClearanceStillOpenRevokesAccessButKeepsTheCaseOpen() {
        exit.setStatus(ExitCase.APPROVED);
        service.exit(exit.getId());
        assertNotNull(emp.getExitedAt());
        assertEquals(ExitCase.APPROVED, exit.getStatus());
    }

    @Test
    void exit_movesReporteesAndPendingApprovalsToTheLeaversManager() {
        UUID reportee = UUID.randomUUID();
        EmployeeManagerHistory row = EmployeeManagerHistory.builder().employeeUserId(reportee).managerUserId(empId).build();
        when(historyRepository.findByManagerUserIdAndEffectiveToIsNull(empId)).thenReturn(List.of(row));
        LeaveRequestApproval pending = LeaveRequestApproval.builder().approverUserId(empId).status(LeaveRequestApproval.PENDING).build();
        when(leaveApprovalRepository.findByStatusAndApproverUserIdIn(eq(LeaveRequestApproval.PENDING), any())).thenReturn(List.of(pending));
        when(leaveApprovalRepository.findByStatusAndApproverUserIdIn(eq(LeaveRequestApproval.WAITING), any())).thenReturn(List.of());

        service.exit(exit.getId());

        assertNotNull(row.getEffectiveTo(), "the old reporting line is closed");
        ArgumentCaptor<EmployeeManagerHistory> saved = ArgumentCaptor.forClass(EmployeeManagerHistory.class);
        verify(historyRepository, atLeast(2)).save(saved.capture());
        assertTrue(saved.getAllValues().stream().anyMatch(h -> reportee.equals(h.getEmployeeUserId()) && mgrId.equals(h.getManagerUserId()) && h.getEffectiveTo() == null));
        assertEquals(mgrId, pending.getApproverUserId());
        verify(notificationService).send(eq(mgrId), eq("EXIT_REPORTEES_REASSIGNED"), any(), any(), any());
    }

    @Test
    void exit_withNoManagerLeavesReporteesAndAsksHrToAssignOne() {
        when(historyRepository.findByEmployeeUserIdAndEffectiveToIsNull(empId)).thenReturn(Optional.empty());
        EmployeeManagerHistory row = EmployeeManagerHistory.builder().employeeUserId(UUID.randomUUID()).managerUserId(empId).build();
        when(historyRepository.findByManagerUserIdAndEffectiveToIsNull(empId)).thenReturn(List.of(row));
        service.exit(exit.getId());
        assertNull(row.getEffectiveTo());
        verify(notificationService).send(eq(hrId), eq("EXIT_REPORTEES_UNASSIGNED"), any(), any(), any());
    }

    @Test
    void exit_isIdempotent() {
        exit.setExitedAt(LocalDateTime.now().minusDays(1));
        service.exit(exit.getId());
        assertNull(emp.getExitedAt());
        assertEquals(3, user.getTokenVersion());
    }

    @Test
    void processExits_closesACaseWhoseClearanceFinishedAfterTheEmployeeLeft() {
        exit.setExitedAt(LocalDateTime.now().minusDays(3));
        when(caseRepository.findByStatus(ExitCase.APPROVED)).thenReturn(List.of());
        when(caseRepository.findByStatus(ExitCase.CLEARANCE_COMPLETED)).thenReturn(List.of(exit));
        assertEquals(1, service.processExits(LocalDate.now()));
        assertEquals(ExitCase.COMPLETED, exit.getStatus());
        assertNotNull(exit.getClosedAt());
        assertEquals(3, user.getTokenVersion(), "access was removed on the last day and is not touched again");
    }

    @Test
    void processExits_leavesAnExitedCaseWithOpenClearanceAlone() {
        exit.setExitedAt(LocalDateTime.now().minusDays(3));
        exit.setStatus(ExitCase.APPROVED);
        when(caseRepository.findByStatus(ExitCase.APPROVED)).thenReturn(List.of(exit));
        when(caseRepository.findByStatus(ExitCase.CLEARANCE_COMPLETED)).thenReturn(List.of());
        assertEquals(0, service.processExits(LocalDate.now()));
        assertEquals(ExitCase.APPROVED, exit.getStatus());
    }
}
