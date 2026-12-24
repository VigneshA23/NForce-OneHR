package com.nforce.onehr.dto.payroll;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * PRK-04 — the New Joinees &amp; Exits step: who joined or left within the run's cycle (among everyone the run covers,
 * which does not need payslips to exist), how each is to be paid, and the Full &amp; Final settlements of the cycle's exits.
 * {@code unitsWorked} is the paid days: days employed in the cycle less LOP. {@code salary} is the gross pay for those
 * units; null when the employee has no salary structure.
 */
public record PayrollJoinersExitsResponse(UUID runId, LocalDate cycleStart, LocalDate cycleEnd, boolean editable,
                                          List<JoinerRow> joiners, List<ExitRow> exits, List<SettlementRow> settlements) {

    /** {@code payAction} is PAY (default), HOLD or ARREARS_NEXT. */
    public record JoinerRow(UUID employeeId, String employeeName, String employeeCode, LocalDate dateOfJoining,
                            BigDecimal unitsWorked, int cycleDays, BigDecimal salary, String payAction, String comment) {}

    /** {@code leaveToEncash} / {@code leaveToRecover} (days) come from the LV-04 exit settlement; null when not computed. */
    public record ExitRow(UUID employeeId, String employeeName, String employeeCode, LocalDate lastWorkingDay,
                          BigDecimal unitsWorked, int cycleDays, BigDecimal salary, BigDecimal leaveToEncash, BigDecimal leaveToRecover,
                          String payAction, String comment) {}

    /** {@code status} is DRAFT or FINALISED; {@code amount} null until the settlement has been calculated. */
    public record SettlementRow(UUID caseId, UUID employeeId, String employeeName, String employeeCode, LocalDate lastWorkingDay,
                                BigDecimal amount, String status, boolean addedToRun) {}
}
