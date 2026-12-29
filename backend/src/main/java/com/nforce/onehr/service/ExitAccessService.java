package com.nforce.onehr.service;

import com.nforce.onehr.dto.exit.ExitDtos.ReporteeDto;
import com.nforce.onehr.entity.*;
import com.nforce.onehr.repository.*;
import com.nforce.onehr.security.EffectivePermissionService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;

/**
 * US-E13: at the end of the last working day the employee becomes "Exited": sessions end, they keep sign-in only for
 * payslips, tax forms and exit documents (enforced by {@code ExEmployeeAccessFilter}), their reportees and pending
 * approvals move to their manager, and the access expires after the configured number of days.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class ExitAccessService {

    public static final String EX_EMPLOYEE_ROLE = "EX_EMPLOYEE";

    private final ExitCaseRepository caseRepository;
    private final ExitEventRepository eventRepository;
    private final ExitSettingsRepository settingsRepository;
    private final EmployeeRepository employeeRepository;
    private final UserRepository userRepository;
    private final EmployeeManagerHistoryRepository historyRepository;
    private final LeaveRequestApprovalRepository leaveApprovalRepository;
    private final NotificationService notificationService;
    private final EffectivePermissionService permissionService;
    private final AuditService auditService;
    private final PlatformTransactionManager transactionManager;
    private final LeaveCancellationService leaveCancellationService;

    // ================================================================== the nightly job

    /** Exits everyone whose last working day is today or earlier. One failing case never blocks the others. */
    public int processExits(LocalDate today) {
        List<ExitCase> due = new ArrayList<>();
        due.addAll(caseRepository.findByStatus(ExitCase.APPROVED));
        due.addAll(caseRepository.findByStatus(ExitCase.CLEARANCE_COMPLETED));
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        int n = 0;
        for (ExitCase c : due) {
            // Already exited: only a case whose clearance finished after the last day is left to close.
            if (c.getExitedAt() != null && !ExitCase.CLEARANCE_COMPLETED.equals(c.getStatus())) continue;
            if (c.getFinalLwd() == null || c.getFinalLwd().isAfter(today)) continue;
            try {
                tx.executeWithoutResult(s -> exit(c.getId()));
                n++;
            } catch (Exception e) {
                log.error("Could not exit case {}", c.getId(), e);
            }
        }
        return n;
    }

    @Transactional
    public void exit(UUID caseId) {
        ExitCase c = caseRepository.findById(caseId).orElseThrow(() -> new NoSuchElementException("Exit case not found"));
        LocalDateTime now = LocalDateTime.now();
        if (c.getExitedAt() != null) {
            // Access was already removed on the last working day; the case was only waiting for clearance.
            if (ExitCase.CLEARANCE_COMPLETED.equals(c.getStatus())) {
                c.setStatus(ExitCase.COMPLETED);
                c.setClosedAt(now);
                caseRepository.save(c);
                eventRepository.save(ExitEvent.builder().caseId(c.getId()).event("COMPLETED")
                        .note("Clearance finished after the last working day").build());
            }
            return;
        }
        UUID userId = c.getEmployeeUserId();

        Employee e = employeeRepository.findById(userId).orElseThrow(() -> new NoSuchElementException("Employee not found"));
        e.setExitedAt(now);
        employeeRepository.save(e);

        // Ends every active session: a token minted before this carries the old version and is rejected.
        User u = userRepository.findById(userId).orElseThrow(() -> new NoSuchElementException("User not found"));
        u.setTokenVersion(u.getTokenVersion() + 1);
        u.setTokenVersionReason("EXITED");
        userRepository.save(u);

        c.setExitedAt(now);
        // Clearance can still be finishing after the last day; only a fully cleared exit is closed here.
        if (ExitCase.CLEARANCE_COMPLETED.equals(c.getStatus())) {
            c.setStatus(ExitCase.COMPLETED);
            c.setClosedAt(now);
        }
        caseRepository.save(c);

        UUID manager = historyRepository.findByEmployeeUserIdAndEffectiveToIsNull(userId).map(EmployeeManagerHistory::getManagerUserId).orElse(null);
        int reassigned = reassignReportees(userId, manager, now);
        int approvals = reassignApprovals(userId, manager);
        leaveCancellationService.cancelPendingAfterExit(userId, c.getFinalLwd() != null ? c.getFinalLwd() : now.toLocalDate());

        eventRepository.save(ExitEvent.builder().caseId(c.getId()).event("EXITED")
                .note("Status set to Exited; access limited to payslips, tax forms and exit documents"
                        + (reassigned > 0 ? "; " + reassigned + " reportee(s) moved to the manager" : "")
                        + (approvals > 0 ? "; " + approvals + " pending approval(s) moved to the manager" : "")).build());
        auditService.log(userId, "EXIT_EMPLOYEE_EXITED", userId);
        for (UUID hr : permissionService.activeUserIdsWithAuthority("exit_management", "APPROVE", "ALL")) {
            if (!hr.equals(userId)) notificationService.send(hr, "EXIT_EMPLOYEE_EXITED", "Employee exited",
                    e.getFullName() + " has exited. Their access is now limited to payslips, tax forms and exit documents.", "/exit/org/" + c.getId());
        }
        if (manager != null && (reassigned > 0 || approvals > 0)) {
            notificationService.send(manager, "EXIT_REPORTEES_REASSIGNED", "Reportees and approvals reassigned to you",
                    e.getFullName() + " has left. " + reassigned + " reportee(s) and " + approvals + " pending approval(s) now report to you.", "/exit/team");
        }
    }

    /** Reportees move to the leaver's manager; with no manager they stay and HR is told to assign one. */
    int reassignReportees(UUID leaver, UUID manager, LocalDateTime now) {
        List<EmployeeManagerHistory> reports = historyRepository.findByManagerUserIdAndEffectiveToIsNull(leaver);
        if (reports.isEmpty()) return 0;
        if (manager == null) {
            for (UUID hr : permissionService.activeUserIdsWithAuthority("exit_management", "APPROVE", "ALL")) {
                notificationService.send(hr, "EXIT_REPORTEES_UNASSIGNED", "Reportees need a manager",
                        reports.size() + " employee(s) still report to someone who has left and there is no manager to move them to. Assign a new reporting manager.", "/exit/org");
            }
            return 0;
        }
        for (EmployeeManagerHistory h : reports) {
            h.setEffectiveTo(now);
            historyRepository.save(h);
            historyRepository.save(EmployeeManagerHistory.builder().employeeUserId(h.getEmployeeUserId()).managerUserId(manager)
                    .effectiveFrom(now).build());
        }
        return reports.size();
    }

    int reassignApprovals(UUID leaver, UUID manager) {
        if (manager == null) return 0;
        int n = 0;
        for (String status : List.of(LeaveRequestApproval.PENDING, LeaveRequestApproval.WAITING)) {
            for (LeaveRequestApproval a : leaveApprovalRepository.findByStatusAndApproverUserIdIn(status, List.of(leaver))) {
                a.setApproverUserId(manager);
                a.setNote("Reassigned from an employee who has exited");
                leaveApprovalRepository.save(a);
                n++;
            }
        }
        return n;
    }

    // ================================================================== reading

    /** People who still report to the employee: HR is asked to assign a new manager before the last working day. */
    @Transactional(readOnly = true)
    public List<ReporteeDto> reportees(UUID caseId) {
        ExitCase c = caseRepository.findById(caseId).orElseThrow(() -> new NoSuchElementException("Exit case not found"));
        List<UUID> ids = historyRepository.findByManagerUserIdAndEffectiveToIsNull(c.getEmployeeUserId()).stream()
                .map(EmployeeManagerHistory::getEmployeeUserId).toList();
        return employeeRepository.findAllById(ids).stream().map(x -> new ReporteeDto(x.getUserId(), x.getFullName(), x.getEmployeeCode())).toList();
    }

    // ================================================================== ex-employee rules

    /** Ex-employee sign-in lasts {@code exAccessDays} after the exit (default 1 year). */
    @Transactional(readOnly = true)
    public boolean accessExpired(LocalDateTime exitedAt) {
        if (exitedAt == null) return false;
        int days = settingsRepository.findById(ExitSettings.SINGLETON_ID).map(ExitSettings::getExAccessDays).orElse(365);
        return exitedAt.toLocalDate().plusDays(days).isBefore(LocalDate.now());
    }

    /** The only places an ex-employee may reach: payslips, tax forms, their own exit documents and sign-in housekeeping. */
    public static boolean allowedForExEmployee(String method, String path) {
        if (path.startsWith("/api/auth/")) return true;
        if (!"GET".equalsIgnoreCase(method)) return false;
        return path.equals("/api/me/permissions") || path.equals("/api/me/access-catalogue")
                || path.equals("/api/payslips/me") || path.startsWith("/api/payslips/me/")
                || path.equals("/api/me/finances/tax") || path.startsWith("/api/me/finances/tax/")
                || path.equals("/api/exit/access") || path.equals("/api/exit/me") || path.equals("/api/exit/me/documents")
                || (path.startsWith("/api/exit/documents/") && path.endsWith("/download"));
    }
}
