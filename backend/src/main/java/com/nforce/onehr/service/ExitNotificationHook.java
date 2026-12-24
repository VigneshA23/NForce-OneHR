package com.nforce.onehr.service;

import com.nforce.onehr.entity.Employee;
import com.nforce.onehr.entity.ExitCase;
import com.nforce.onehr.entity.User;
import com.nforce.onehr.repository.EmployeeRepository;
import com.nforce.onehr.repository.ExitCaseRepository;
import com.nforce.onehr.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * US-E15: every {@code EXIT_*} in-app notification is also emailed. Two rules live here so no caller has to remember them:
 * an absconding employee is told nothing, and once someone has exited the email goes to their personal address,
 * never the work one.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class ExitNotificationHook {

    private static final Set<String> DEAD = Set.of(ExitCase.REJECTED, ExitCase.WITHDRAWN);

    private final ExitCaseRepository caseRepository;
    private final EmployeeRepository employeeRepository;
    private final UserRepository userRepository;
    private final EmailService emailService;

    static boolean applies(String type) {
        return type != null && type.startsWith("EXIT_");
    }

    /** False when the recipient is an employee on an absconding case: nothing is sent to them, in-app or email. */
    @Transactional(readOnly = true)
    public boolean allow(UUID userId) {
        List<ExitCase> cases = caseRepository.findByEmployeeUserIdOrderByCreatedAtDesc(userId);
        return cases.stream().noneMatch(c -> "ABSCONDING".equals(c.getExitType()) && !DEAD.contains(c.getStatus()));
    }

    /** Emails the notification; failures are logged, never thrown (the in-app notification is already saved). */
    @Transactional(readOnly = true)
    public void email(UUID userId, String title, String message) {
        try {
            Employee emp = employeeRepository.findById(userId).orElse(null);
            User user = userRepository.findById(userId).orElse(null);
            if (user == null) return;
            String to = user.getEmail();
            String name = emp == null ? user.getEmail() : emp.getFullName();
            if (emp != null && emp.getExitedAt() != null) {
                to = emp.getPersonalEmail() == null || emp.getPersonalEmail().isBlank() ? null : emp.getPersonalEmail().trim();
            }
            if (to == null) return;
            emailService.sendExitEmail(to, name, title, title, message);
        } catch (Exception e) {
            log.warn("Could not email exit notification to {}: {}", userId, e.getMessage());
        }
    }
}
