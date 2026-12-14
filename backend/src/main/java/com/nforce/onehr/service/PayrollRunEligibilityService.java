package com.nforce.onehr.service;

import com.nforce.onehr.entity.Employee;
import com.nforce.onehr.entity.EmployeeCompensation;
import com.nforce.onehr.entity.PayrollRun;
import com.nforce.onehr.repository.EmployeeCompensationRepository;
import com.nforce.onehr.repository.EmployeeRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Who a payroll run covers, independent of whether payslips exist yet (an OPEN run has none): employees with
 * compensation effective on the cycle's last day who were actually employed during the cycle. The same rule
 * {@code PayrollRunService#process} uses to decide who gets a payslip (before processing holds).
 */
@Service
@RequiredArgsConstructor
public class PayrollRunEligibilityService {

    private final EmployeeCompensationRepository employeeCompensationRepository;
    private final EmployeeRepository employeeRepository;

    public List<UUID> eligibleEmployeeIds(PayrollRun run) {
        List<EmployeeCompensation> compensations = employeeCompensationRepository.findAllEffectiveAt(run.getCycleEnd());
        Map<UUID, Employee> employees = employeeRepository
                .findAllById(compensations.stream().map(EmployeeCompensation::getEmployeeId).collect(Collectors.toList()))
                .stream().collect(Collectors.toMap(Employee::getUserId, e -> e));
        List<UUID> out = new ArrayList<>();
        for (EmployeeCompensation c : compensations) {
            Employee e = employees.get(c.getEmployeeId());
            if (e == null || e.getJoiningDate() == null) continue;
            LocalDate exit = e.getLastWorkingDay();
            if (!e.getJoiningDate().isAfter(run.getCycleEnd()) && (exit == null || !exit.isBefore(run.getCycleStart()))) {
                out.add(c.getEmployeeId());
            }
        }
        return out;
    }
}
