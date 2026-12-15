package com.nforce.onehr.service;

import com.nforce.onehr.dto.payroll.PayrollJoinersExitsResponse;
import com.nforce.onehr.dto.payroll.PayrollJoinersExitsResponse.*;
import com.nforce.onehr.dto.payroll.SetPayActionRequest;
import com.nforce.onehr.entity.*;
import com.nforce.onehr.repository.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * PRK-04 — New Joinees &amp; Exits step. Covers everyone the run covers (not just people with payslips, so it works on
 * an OPEN run), stores the pay action chosen for each joiner / leaver, and lists the cycle's Full &amp; Final settlements.
 * The pay action only takes effect at the next Process Payroll (see {@link PayrollRunSettlementService}).
 */
@Service
@RequiredArgsConstructor
public class PayrollJoinersExitsService {

    private final PayrollRunRepository payrollRunRepository;
    private final PayrollRunEligibilityService eligibilityService;
    private final EmployeeRepository employeeRepository;
    private final LeaveExitService leaveExitService;
    private final PayrollLopCalculationRepository lopRepository;
    private final PayrollRunPayActionRepository payActionRepository;
    private final ExitNoticeService noticeService;
    private final ExitFnfService fnfService;
    private final UserRepository userRepository;
    private final PayrollRunStepService stepService;

    @Transactional(readOnly = true)
    public PayrollJoinersExitsResponse build(UUID runId) {
        PayrollRun run = requireRun(runId);
        List<UUID> employeeIds = eligibilityService.eligibleEmployeeIds(run);
        Map<UUID, PayrollRunPayAction> actions = payActionRepository.findByPayrollRunId(runId).stream()
                .collect(Collectors.toMap(PayrollRunPayAction::getEmployeeId, Function.identity(), (a, b) -> a));

        List<JoinerRow> joiners = employeeRepository.findJoinersInRange(employeeIds, run.getCycleStart(), run.getCycleEnd()).stream()
                .map(e -> {
                    PayrollRunPayAction a = actions.get(e.getUserId());
                    Pay p = pay(run, e);
                    return new JoinerRow(e.getUserId(), e.getFullName(), e.getEmployeeCode(), e.getJoiningDate(), p.units, p.cycleDays, p.salary,
                            a == null ? PayrollRunPayAction.PAY : a.getPayAction(), a == null ? null : a.getComment());
                })
                .sorted(Comparator.comparing(JoinerRow::dateOfJoining).thenComparing(JoinerRow::employeeName, Comparator.nullsLast(String::compareToIgnoreCase)))
                .toList();

        List<Employee> leavers = employeeRepository.findExitsInRange(employeeIds, run.getCycleStart(), run.getCycleEnd());
        // LV-04: each leaver's leave position as last computed (nightly, or when the exit cycle is prorated).
        Map<UUID, List<LeaveExitSettlement>> settlements = leaveExitService.stored(leavers.stream().map(Employee::getUserId).toList());
        List<ExitRow> exits = leavers.stream()
                .map(e -> {
                    PayrollRunPayAction a = actions.get(e.getUserId());
                    Pay p = pay(run, e);
                    List<LeaveExitSettlement> s = settlements.get(e.getUserId());
                    BigDecimal encash = s == null || s.isEmpty() ? null : s.stream().map(LeaveExitSettlement::getEncashableDays).reduce(BigDecimal.ZERO, BigDecimal::add);
                    BigDecimal recover = s == null || s.isEmpty() ? null : s.stream().map(LeaveExitSettlement::getRecoveryDays).reduce(BigDecimal.ZERO, BigDecimal::add);
                    return new ExitRow(e.getUserId(), e.getFullName(), e.getEmployeeCode(), e.getLastWorkingDay(), p.units, p.cycleDays, p.salary,
                            encash, recover, a == null ? PayrollRunPayAction.PAY : a.getPayAction(), a == null ? null : a.getComment());
                })
                .sorted(Comparator.comparing(ExitRow::lastWorkingDay).thenComparing(ExitRow::employeeName, Comparator.nullsLast(String::compareToIgnoreCase)))
                .toList();

        List<ExitFnfService.CycleEntry> entries = fnfService.cycleEntries(employeeIds, run.getCycleStart(), run.getCycleEnd());
        Map<UUID, Employee> people = employeeRepository.findAllById(entries.stream().map(ExitFnfService.CycleEntry::employeeId).toList()).stream()
                .collect(Collectors.toMap(Employee::getUserId, Function.identity(), (a, b) -> a));
        List<SettlementRow> rows = entries.stream()
                .map(c -> {
                    Employee e = people.get(c.employeeId());
                    return new SettlementRow(c.caseId(), c.employeeId(), e == null ? "Unknown" : e.getFullName(), e == null ? null : e.getEmployeeCode(),
                            c.lastWorkingDay(), c.netAmount(), c.finalized() ? "FINALISED" : "DRAFT", runId.equals(c.payrollRunId()));
                })
                .sorted(Comparator.comparing(SettlementRow::lastWorkingDay).thenComparing(SettlementRow::employeeName, Comparator.nullsLast(String::compareToIgnoreCase)))
                .toList();

        return new PayrollJoinersExitsResponse(runId, run.getCycleStart(), run.getCycleEnd(), PayrollRunStatus.isEditable(run.getStatus()), joiners, exits, rows);
    }

    /** Stores the pay action (and comment) for a joiner or leaver of this run. Takes effect at the next Process Payroll. */
    @Transactional
    public void setPayAction(UUID runId, SetPayActionRequest req, String actorEmail) {
        PayrollRun run = requireRun(runId);
        if (!PayrollRunStatus.isEditable(run.getStatus())) {
            throw new IllegalStateException("This run is LOCKED — unlock it to change a pay action");
        }
        List<UUID> covered = eligibilityService.eligibleEmployeeIds(run);
        boolean joinerOrLeaver = !employeeRepository.findJoinersInRange(covered, run.getCycleStart(), run.getCycleEnd()).stream()
                .filter(e -> e.getUserId().equals(req.getEmployeeId())).toList().isEmpty()
                || !employeeRepository.findExitsInRange(covered, run.getCycleStart(), run.getCycleEnd()).stream()
                .filter(e -> e.getUserId().equals(req.getEmployeeId())).toList().isEmpty();
        if (!joinerOrLeaver) {
            throw new IllegalArgumentException("Pay actions apply only to employees who joined or leave within this cycle");
        }
        User actor = userRepository.findByEmail(actorEmail).orElseThrow(() -> new IllegalStateException("Actor not found"));
        PayrollRunPayAction row = payActionRepository.findByPayrollRunIdAndEmployeeId(runId, req.getEmployeeId())
                .orElseGet(() -> PayrollRunPayAction.builder().payrollRunId(runId).employeeId(req.getEmployeeId()).build());
        row.setPayAction(req.getAction());
        row.setComment(req.getComment() == null || req.getComment().isBlank() ? null : req.getComment().trim());
        row.setUpdatedBy(actor.getId());
        payActionRepository.save(row);
        stepService.touchAs(runId, PayrollRunStep.JOINERS_EXITS, actorEmail);
    }

    private record Pay(BigDecimal units, int cycleDays, BigDecimal salary) {}

    /** Paid days (employed days in the cycle less LOP) and the gross pay for them. */
    private Pay pay(PayrollRun run, Employee e) {
        LocalDate start = e.getJoiningDate() != null && e.getJoiningDate().isAfter(run.getCycleStart()) ? e.getJoiningDate() : run.getCycleStart();
        LocalDate end = e.getLastWorkingDay() != null && e.getLastWorkingDay().isBefore(run.getCycleEnd()) ? e.getLastWorkingDay() : run.getCycleEnd();
        int cycleDays = (int) ChronoUnit.DAYS.between(run.getCycleStart(), run.getCycleEnd()) + 1;
        BigDecimal employed = BigDecimal.valueOf(Math.max(0, ChronoUnit.DAYS.between(start, end) + 1));
        BigDecimal lop = lopRepository.findByEmployeeIdAndCycleStartAndCycleEnd(e.getUserId(), run.getCycleStart(), run.getCycleEnd())
                .map(c -> c.getOverrideLopDays() != null ? c.getOverrideLopDays() : c.getComputedLopDays()).orElse(BigDecimal.ZERO);
        BigDecimal units = employed.subtract(lop).max(BigDecimal.ZERO);
        BigDecimal monthly = noticeService.monthlyPay(e.getUserId(), end, ExitNoticeService.GROSS);
        BigDecimal salary = monthly == null ? null
                : monthly.multiply(units).divide(BigDecimal.valueOf(cycleDays), 2, RoundingMode.HALF_UP);
        return new Pay(units, cycleDays, salary);
    }

    private PayrollRun requireRun(UUID runId) {
        return payrollRunRepository.findById(runId).orElseThrow(() -> new NoSuchElementException("Payroll run not found"));
    }
}
