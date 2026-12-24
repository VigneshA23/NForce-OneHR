package com.nforce.onehr.service;

import com.nforce.onehr.entity.*;
import com.nforce.onehr.repository.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** Who a payroll run pays, and who it says it does not pay. */
@ExtendWith(MockitoExtension.class)
class PayrollRunEligibilityServiceTest {

    @Mock private EmployeeCompensationRepository employeeCompensationRepository;
    @Mock private EmployeeRepository employeeRepository;
    @Mock private PayslipRepository payslipRepository;
    @Mock private PayGroupRepository payGroupRepository;
    @Mock private PayrollRunRepository payrollRunRepository;
    @InjectMocks private PayrollRunEligibilityService service;

    private final UUID staff = UUID.randomUUID();
    private final UUID interns = UUID.randomUUID();
    private final UUID asha = UUID.randomUUID();
    private final UUID ravi = UUID.randomUUID();
    private final LocalDate start = LocalDate.of(2026, 6, 1);
    private final LocalDate end = LocalDate.of(2026, 6, 30);
    private PayrollRun run;

    private EmployeeCompensation salary(UUID employee, UUID payGroup) {
        return EmployeeCompensation.builder().id(UUID.randomUUID()).employeeId(employee).payGroupId(payGroup).ctc(BigDecimal.TEN).build();
    }

    private Employee person(UUID id, String name) {
        return Employee.builder().userId(id).fullName(name).employeeCode(name.toUpperCase()).joiningDate(LocalDate.of(2020, 1, 1)).build();
    }

    @BeforeEach
    void setUp() {
        run = PayrollRun.builder().id(UUID.randomUUID()).payGroupId(staff).cycleStart(start).cycleEnd(end).status(PayrollRunStatus.PROCESSED).build();
        lenient().when(employeeCompensationRepository.findAllEffectiveAt(end)).thenReturn(List.of(salary(asha, staff), salary(ravi, interns)));
        lenient().when(employeeRepository.findAllById(any())).thenAnswer(i -> {
            java.util.List<Employee> out = new java.util.ArrayList<>();
            for (Object id : (Iterable<?>) i.getArgument(0)) {
                if (asha.equals(id)) out.add(person(asha, "Asha"));
                if (ravi.equals(id)) out.add(person(ravi, "Ravi"));
            }
            return out;
        });
    }

    private Payslip slip(PayrollRun of, UUID employee, boolean paid) {
        return Payslip.builder().id(UUID.randomUUID()).payrollRun(of).employeeId(employee).paidAt(paid ? LocalDateTime.now() : null).build();
    }

    @Test
    void onlyTheRunsOwnPayGroupIsPaid() {
        assertEquals(List.of(asha), service.eligibleEmployeeIds(run));
    }

    @Test
    void someoneOfAnotherGroupThisRunAlreadyPaidUnderTheOldRule_staysInIt() {
        when(payslipRepository.findByPayrollRunId(run.getId())).thenReturn(List.of(slip(run, ravi, true)));
        assertEquals(Set.of(asha, ravi), Set.copyOf(service.eligibleEmployeeIds(run)));
    }

    @Test
    void someoneAlreadyInAnotherLockedRunOfTheSameCycle_isNotPaidTwice_andIsNamed() {
        PayrollRun other = PayrollRun.builder().id(UUID.randomUUID()).payGroupId(interns).cycleStart(start).cycleEnd(end).status(PayrollRunStatus.LOCKED).build();
        when(payslipRepository.findInOtherLockedRuns(run.getId(), start, end)).thenReturn(List.of(slip(other, asha, false)));

        assertEquals(List.of(), service.eligibleEmployeeIds(run));
        assertEquals("Asha: Already paid for this cycle in another locked payroll",
                service.notCovered(run).stream().map(n -> n.employeeName() + ": " + n.reason()).findFirst().orElseThrow());
    }

    @Test
    void employeesWithoutASalaryOrPayGroup_areNamed() {
        UUID meena = UUID.randomUUID();
        when(employeeRepository.findEmployedWithoutSalary(start, end)).thenReturn(List.<Object[]>of(new Object[]{meena, "Meena", "E9"}));

        PayrollRunEligibilityService.NotCovered row = service.notCovered(run).get(0);

        assertEquals("Meena", row.employeeName());
        assertEquals("E9", row.employeeCode());
        assertEquals("No salary or pay group on the last day of the cycle", row.reason());
    }

    @Test
    void otherPayGroups_showTheirHeadcountAndWhetherTheirRunIsOpen() {
        when(payGroupRepository.findAllById(Set.of(interns))).thenReturn(List.of(
                PayGroup.builder().id(interns).name("Interns").cycleStartDay(1).cycleEndDay(31).build()));
        when(payrollRunRepository.findByPayGroupIdAndCycleStartAndCycleEnd(interns, start, end)).thenReturn(Optional.empty());

        assertEquals(List.of(new PayrollRunEligibilityService.OtherPayGroup(interns, "Interns", 1, null)), service.otherPayGroups(run));
    }
}
