package com.nforce.onehr.service;

import com.nforce.onehr.entity.*;
import com.nforce.onehr.repository.*;
import com.nforce.onehr.security.EffectivePermissionService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.*;
import java.util.stream.Collectors;

/**
 * US-E15: reminders at last working day minus 7 and minus 1 days to the employee, their manager and HR, listing the
 * clearance items still pending. The 7-day reminder also tells HR about reportees who still need a new manager (US-E13)
 * and nudges the employee about an unfilled exit interview. Each reminder is sent once per case (recorded as an event).
 * An absconding employee is never reminded (the notification hook drops it).
 */
@Service
@RequiredArgsConstructor
public class ExitReminderService {

    static final int[] OFFSETS = {7, 1};

    private final ExitCaseRepository caseRepository;
    private final ExitEventRepository eventRepository;
    private final ExitClearanceTaskRepository taskRepository;
    private final ExitInterviewResponseRepository interviewRepository;
    private final EmployeeRepository employeeRepository;
    private final EmployeeManagerHistoryRepository historyRepository;
    private final EffectivePermissionService permissionService;
    private final NotificationService notificationService;

    @Transactional
    public int remind(LocalDate today) {
        int sent = 0;
        List<ExitCase> live = new ArrayList<>(caseRepository.findByStatus(ExitCase.APPROVED));
        live.addAll(caseRepository.findByStatus(ExitCase.CLEARANCE_COMPLETED));
        for (ExitCase c : live) {
            if (c.getFinalLwd() == null || c.getExitedAt() != null) continue;
            for (int offset : OFFSETS) {
                if (!c.getFinalLwd().minusDays(offset).equals(today)) continue;
                String key = "REMINDER_" + offset;
                boolean done = eventRepository.findByCaseIdOrderByCreatedAtAsc(c.getId()).stream().anyMatch(e -> key.equals(e.getEvent()));
                if (done) continue;
                send(c, offset);
                eventRepository.save(ExitEvent.builder().caseId(c.getId()).event(key).note("Reminder sent: last working day in " + offset + " day(s)").build());
                sent++;
            }
        }
        return sent;
    }

    private void send(ExitCase c, int offset) {
        String name = employeeRepository.findById(c.getEmployeeUserId()).map(Employee::getFullName).orElse("The employee");
        List<String> pending = taskRepository.findByCaseIdOrderByCreatedAtAsc(c.getId()).stream()
                .filter(t -> ExitClearanceTask.PENDING.equals(t.getStatus()) || ExitClearanceTask.DUES_FOUND.equals(t.getStatus()))
                .map(t -> t.getDepartment() + ": " + t.getTitle()).toList();
        boolean interviewPending = !interviewRepository.existsByCaseId(c.getId());
        String items = pending.isEmpty() ? "All clearance items are cleared." : "Pending clearance: " + String.join("; ", pending) + ".";
        String when = offset == 1 ? "tomorrow" : "in " + offset + " days";
        String base = "last working day is " + when + " (" + c.getFinalLwd() + "). " + items;

        notificationService.send(c.getEmployeeUserId(), "EXIT_LWD_REMINDER", "Your last working day is " + when,
                "Your " + base + (interviewPending ? " Your exit interview is still pending." : ""), "/exit/my-request");
        if (c.getApproverUserId() != null) {
            notificationService.send(c.getApproverUserId(), "EXIT_LWD_REMINDER", name + "'s last working day is " + when,
                    name + "'s " + base, "/exit/team");
        }
        for (UUID hr : permissionService.activeUserIdsWithAuthority("exit_management", "APPROVE", "ALL")) {
            if (hr.equals(c.getEmployeeUserId()) || hr.equals(c.getApproverUserId())) continue;
            notificationService.send(hr, "EXIT_LWD_REMINDER", name + "'s last working day is " + when, name + "'s " + base, "/exit/org/" + c.getId());
        }
        if (offset == 7) {
            long reportees = historyRepository.findByManagerUserIdAndEffectiveToIsNull(c.getEmployeeUserId()).size();
            if (reportees > 0) {
                String msg = name + " has " + reportees + " reportee(s). Assign a new reporting manager before " + c.getFinalLwd() + ".";
                for (UUID hr : permissionService.activeUserIdsWithAuthority("exit_management", "APPROVE", "ALL")) {
                    if (!hr.equals(c.getEmployeeUserId())) notificationService.send(hr, "EXIT_REPORTEES_UNASSIGNED", "Reportees need a new manager", msg, "/exit/org/" + c.getId());
                }
            }
        }
    }
}
