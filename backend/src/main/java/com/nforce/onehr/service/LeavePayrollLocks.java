package com.nforce.onehr.service;

import com.nforce.onehr.entity.Payslip;
import com.nforce.onehr.entity.PayrollRunStatus;
import com.nforce.onehr.repository.PayslipRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * LV-09: the employee's payroll cycles overlapping a date range whose run is past draft (submitted, approved or
 * disbursed) — "locked": a change to leave in them is no longer picked up by simply regenerating a draft.
 */
@Component
@RequiredArgsConstructor
public class LeavePayrollLocks {

    static final Set<String> LOCKED_RUNS = Set.of(PayrollRunStatus.SUBMITTED, PayrollRunStatus.APPROVED, PayrollRunStatus.DISBURSED);
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMM yyyy");

    private final PayslipRepository payslipRepository;

    /** e.g. ["1 Nov 2026 to 30 Nov 2026"], one per locked cycle overlapping [from, to]; empty when none. */
    public List<String> lockedCycles(UUID employeeUserId, LocalDate from, LocalDate to) {
        List<Payslip> slips = payslipRepository.findVisibleForEmployeeBetween(employeeUserId, from, to.plusDays(62), LOCKED_RUNS);
        Set<String> seen = new HashSet<>();
        List<String> out = new ArrayList<>();
        for (Payslip p : slips) {
            LocalDate start = p.getPayrollRun().getCycleStart();
            LocalDate end = p.getPayrollRun().getCycleEnd();
            if (start.isAfter(to) || end.isBefore(from)) continue;
            String cycle = start.format(DAY) + " to " + end.format(DAY);
            if (seen.add(cycle)) out.add(cycle);
        }
        java.util.Collections.reverse(out); // the query lists the latest cycle first
        return out;
    }

    public static String describe(List<String> cycles) {
        return "Payroll for " + String.join(", ", cycles) + (cycles.size() == 1 ? " is" : " are") + " already processed";
    }
}
