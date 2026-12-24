package com.nforce.onehr.service;

import com.nforce.onehr.entity.LeaveLedgerEntry;
import com.nforce.onehr.entity.LeaveType;
import com.nforce.onehr.repository.LeaveLedgerEntryRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Map;
import java.util.UUID;

/**
 * LV-11: writes leave ledger entries. Every place that changes a yearly paid-leave balance calls this in the same
 * transaction, so the ledger always matches the balance rows. Depends on nothing but its repository, so any
 * balance-changing service can use it. Zero-day movements and types without a yearly balance are skipped.
 */
@Component
@RequiredArgsConstructor
public class LeaveLedger {

    private final LeaveLedgerEntryRepository repository;

    /** One entry; {@code sourceType} / {@code sourceId} point at what caused it (request, transfer, penalty…). */
    public void record(UUID employeeUserId, LeaveType type, int year, LocalDate date, String entryType, String bucket,
                       BigDecimal days, String sourceType, UUID sourceId, String note, UUID actorId) {
        if (days == null || days.signum() == 0 || type == null || !type.isAnnualBalance()) return;
        repository.save(LeaveLedgerEntry.builder()
                .employeeUserId(employeeUserId).leaveTypeId(type.getId()).year(year)
                .entryDate(date == null ? LeaveBalanceService.yearStart(year) : date)
                .entryType(entryType).bucket(bucket == null ? LeaveLedgerEntry.CURRENT : bucket)
                .days(days).sourceType(sourceType).sourceId(sourceId).note(note).createdBy(actorId)
                .build());
    }

    /**
     * A year-end close: the closed year loses its carried, encashed and lapsed days (dated 31 December) and the next
     * year gains the carried days (1 January). {@code reverse}: a rollback, the same entries with opposite signs.
     */
    public void yearEnd(UUID employeeUserId, LeaveType type, int fromYear, BigDecimal carried, BigDecimal encashed,
                        BigDecimal lapsed, UUID transferId, UUID actorId, boolean reverse) {
        BigDecimal sign = reverse ? BigDecimal.ONE : BigDecimal.ONE.negate();
        LocalDate close = LeaveBalanceService.yearEnd(fromYear);
        String suffix = reverse ? " (year-end rolled back)" : "";
        record(employeeUserId, type, fromYear, close, LeaveLedgerEntry.CARRY_FORWARD, LeaveLedgerEntry.CURRENT,
                nz(carried).multiply(sign), "YEAR_END", transferId, "Carried forward to " + LeaveBalanceService.yearLabel(fromYear + 1) + suffix, actorId);
        record(employeeUserId, type, fromYear, close, LeaveLedgerEntry.ENCASHMENT, LeaveLedgerEntry.CURRENT,
                nz(encashed).multiply(sign), "YEAR_END", transferId, "Encashed at year end" + suffix, actorId);
        record(employeeUserId, type, fromYear, close, LeaveLedgerEntry.LAPSE, LeaveLedgerEntry.CURRENT,
                nz(lapsed).multiply(sign), "YEAR_END", transferId, "Lapsed at year end" + suffix, actorId);
        record(employeeUserId, type, fromYear + 1, LeaveBalanceService.yearStart(fromYear + 1), LeaveLedgerEntry.CARRY_FORWARD,
                LeaveLedgerEntry.CARRIED, nz(carried).multiply(sign.negate()), "YEAR_END", transferId,
                "Carried forward from " + LeaveBalanceService.yearLabel(fromYear) + suffix, actorId);
    }

    /**
     * LV-15: a negative balance (advance leave) leaves the closed year, bringing it back to zero, and becomes days
     * already used in the next one, where its credits pay it off. {@code reverse}: a rolled-back year-end.
     */
    public void advanceCarried(UUID employeeUserId, LeaveType type, int fromYear, BigDecimal days, UUID transferId,
                               UUID actorId, boolean reverse) {
        BigDecimal sign = reverse ? BigDecimal.ONE.negate() : BigDecimal.ONE;
        String suffix = reverse ? " (year-end rolled back)" : "";
        record(employeeUserId, type, fromYear, LeaveBalanceService.yearEnd(fromYear), LeaveLedgerEntry.CARRY_FORWARD, LeaveLedgerEntry.CURRENT,
                nz(days).multiply(sign), "YEAR_END", transferId, "Advance leave carried to " + LeaveBalanceService.yearLabel(fromYear + 1) + suffix, actorId);
        record(employeeUserId, type, fromYear + 1, LeaveBalanceService.yearStart(fromYear + 1), LeaveLedgerEntry.CARRY_FORWARD,
                LeaveLedgerEntry.CURRENT, nz(days).multiply(sign.negate()), "YEAR_END", transferId,
                "Advance leave carried from " + fromYear + ", paid off by this year's credits" + suffix, actorId);
    }

    private static BigDecimal nz(BigDecimal d) {
        return d == null ? BigDecimal.ZERO : d;
    }

    /** A movement split per leave year (e.g. a request spanning December and January); {@code sign} -1 or +1. */
    public void recordPerYear(UUID employeeUserId, LeaveType type, Map<Integer, BigDecimal> perYear, LocalDate firstDate,
                              int sign, String entryType, String sourceType, UUID sourceId, String note, UUID actorId) {
        perYear.forEach((year, days) -> {
            LocalDate date = firstDate != null && LeaveBalanceService.leaveYearOf(firstDate) == year
                    ? firstDate : LeaveBalanceService.yearStart(year);
            record(employeeUserId, type, year, date, entryType, LeaveLedgerEntry.CURRENT,
                    days.multiply(BigDecimal.valueOf(sign)), sourceType, sourceId, note, actorId);
        });
    }
}
