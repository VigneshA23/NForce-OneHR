package com.nforce.onehr.service;

import com.nforce.onehr.entity.*;
import com.nforce.onehr.repository.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Who a payroll run covers, independent of whether payslips exist yet (an OPEN run has none): the run's own pay group -
 * the group on the salary in force on the cycle's last day - who were employed during the cycle. The group on the last
 * day pays the whole cycle, so someone who changes group inside a cycle is paid once.
 *
 * <p>Two exceptions protect money that already moved: someone already marked as paid in this run stays in it, and
 * someone whose payslip for the same cycle is already locked in another run is left out.
 */
@Service
@RequiredArgsConstructor
public class PayrollRunEligibilityService {

    private final EmployeeCompensationRepository employeeCompensationRepository;
    private final EmployeeRepository employeeRepository;
    private final PayslipRepository payslipRepository;
    private final PayGroupRepository payGroupRepository;
    private final PayrollRunRepository payrollRunRepository;

    /** {@code covered}: the salary each person is paid by, on the last day of the cycle. {@code notEmployed}: in the pay group, but not employed in the cycle. */
    public record Coverage(List<EmployeeCompensation> covered, Set<UUID> notEmployed, Set<UUID> paidInAnotherRun) {}

    /** Someone who works in the cycle but gets nothing from this run although nobody chose to leave them out. */
    public record NotCovered(UUID employeeId, String employeeName, String employeeCode, String reason) {}

    /** Another pay group employed in the cycle, with the status of its own run (null = not opened). */
    public record OtherPayGroup(UUID payGroupId, String name, int employees, String runStatus) {}

    public Coverage coverage(PayrollRun run) {
        return coverage(run, employeeCompensationRepository.findAllEffectiveAt(run.getCycleEnd()));
    }

    private Coverage coverage(PayrollRun run, List<EmployeeCompensation> compensations) {
        Set<UUID> paidHere = payslipRepository.findByPayrollRunId(run.getId()).stream()
                .filter(p -> p.getPaidAt() != null).map(Payslip::getEmployeeId).collect(Collectors.toSet());
        Set<UUID> lockedElsewhere = payslipRepository.findInOtherLockedRuns(run.getId(), run.getCycleStart(), run.getCycleEnd()).stream()
                .filter(p -> p.getPayrollRun().getCycleStart().equals(run.getCycleStart()) && p.getPayrollRun().getCycleEnd().equals(run.getCycleEnd()))
                .map(Payslip::getEmployeeId).filter(id -> !paidHere.contains(id)).collect(Collectors.toSet());

        List<EmployeeCompensation> group = compensations.stream()
                .filter(c -> run.getPayGroupId().equals(c.getPayGroupId()) || paidHere.contains(c.getEmployeeId())).toList();
        Map<UUID, Employee> employees = employees(group);
        List<EmployeeCompensation> covered = new ArrayList<>();
        Set<UUID> notEmployed = new HashSet<>();
        Set<UUID> paidInAnotherRun = new HashSet<>();
        for (EmployeeCompensation c : group) {
            if (!employedInCycle(employees.get(c.getEmployeeId()), run)) notEmployed.add(c.getEmployeeId());
            else if (lockedElsewhere.contains(c.getEmployeeId())) paidInAnotherRun.add(c.getEmployeeId());
            else covered.add(c);
        }
        return new Coverage(covered, notEmployed, paidInAnotherRun);
    }

    /** A locked run also keeps everyone it already paid: older runs paid every pay group. */
    public List<UUID> eligibleEmployeeIds(PayrollRun run) {
        Set<UUID> out = new LinkedHashSet<>();
        coverage(run).covered().forEach(c -> out.add(c.getEmployeeId()));
        if (PayrollRunStatus.LOCKED.equals(run.getStatus())) {
            payslipRepository.findByPayrollRunId(run.getId()).forEach(p -> out.add(p.getEmployeeId()));
        }
        return new ArrayList<>(out);
    }

    /** People who would otherwise be missing from this payroll without anyone noticing. */
    public List<NotCovered> notCovered(PayrollRun run) {
        List<NotCovered> out = new ArrayList<>();
        for (Object[] row : employeeRepository.findEmployedWithoutSalary(run.getCycleStart(), run.getCycleEnd())) {
            out.add(new NotCovered((UUID) row[0], (String) row[1], (String) row[2], "No salary or pay group on the last day of the cycle"));
        }
        if (PayrollRunStatus.LOCKED.equals(run.getStatus())) return out;
        Coverage coverage = coverage(run);
        Map<UUID, Employee> people = employeeRepository.findAllById(coverage.paidInAnotherRun()).stream()
                .collect(Collectors.toMap(Employee::getUserId, e -> e));
        for (Employee e : people.values()) {
            out.add(new NotCovered(e.getUserId(), e.getFullName(), e.getEmployeeCode(), "Already paid for this cycle in another locked payroll"));
        }
        return out;
    }

    public List<OtherPayGroup> otherPayGroups(PayrollRun run) {
        List<EmployeeCompensation> others = employeeCompensationRepository.findAllEffectiveAt(run.getCycleEnd()).stream()
                .filter(c -> !run.getPayGroupId().equals(c.getPayGroupId())).toList();
        if (others.isEmpty()) return List.of();
        Map<UUID, Employee> employees = employees(others);
        Map<UUID, Integer> countByGroup = new LinkedHashMap<>();
        for (EmployeeCompensation c : others) {
            if (employedInCycle(employees.get(c.getEmployeeId()), run)) countByGroup.merge(c.getPayGroupId(), 1, Integer::sum);
        }
        List<OtherPayGroup> out = new ArrayList<>();
        for (PayGroup g : payGroupRepository.findAllById(countByGroup.keySet())) {
            PayCycleWindow window = g.resolveCycle(run.getCycleEnd());
            String status = payrollRunRepository.findByPayGroupIdAndCycleStartAndCycleEnd(g.getId(), window.start(), window.end())
                    .map(PayrollRun::getStatus).orElse(null);
            out.add(new OtherPayGroup(g.getId(), g.getName(), countByGroup.get(g.getId()), status));
        }
        out.sort(Comparator.comparing(OtherPayGroup::name, Comparator.nullsLast(String::compareToIgnoreCase)));
        return out;
    }

    private Map<UUID, Employee> employees(List<EmployeeCompensation> compensations) {
        return employeeRepository.findAllById(compensations.stream().map(EmployeeCompensation::getEmployeeId).collect(Collectors.toList()))
                .stream().collect(Collectors.toMap(Employee::getUserId, e -> e));
    }

    private static boolean employedInCycle(Employee e, PayrollRun run) {
        if (e == null || e.getJoiningDate() == null) return false;
        LocalDate exit = e.getLastWorkingDay();
        return !e.getJoiningDate().isAfter(run.getCycleEnd()) && (exit == null || !exit.isBefore(run.getCycleStart()));
    }
}
