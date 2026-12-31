package com.nforce.onehr.service;

import com.nforce.onehr.entity.LeaveBalance;
import com.nforce.onehr.entity.LeaveLedgerEntry;
import com.nforce.onehr.entity.LeaveType;
import com.nforce.onehr.repository.LeaveBalanceRepository;
import com.nforce.onehr.repository.LeaveLedgerEntryRepository;
import com.nforce.onehr.repository.LeaveTypeRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * "Deduct from leave" on a payroll run's No Attendance step: a day without attendance is paid and taken from the
 * employee's balance of the chosen leave type. The days are booked when the run is locked and given back when it is
 * unlocked, like a leave debt settlement ({@link LeaveDebtService}), because until then the decision can still change.
 * Every movement is a leave ledger entry pointing at the run, and an unlock undoes exactly those entries.
 */
@Service
@RequiredArgsConstructor
public class PayrollAbsenceLeaveService {

    static final String SOURCE = "PAYROLL_ABSENCE";
    private static final BigDecimal ZERO = BigDecimal.ZERO;

    private final LeaveTypeRepository leaveTypeRepository;
    private final LeaveBalanceRepository balanceRepository;
    private final LeaveBalanceService leaveBalanceService;
    private final LeaveEligibilityService eligibilityService;
    private final LeaveLedger ledger;
    private final LeaveLedgerEntryRepository ledgerRepository;

    /** The leave type, when days can be taken from it: active, paid and with a yearly balance. */
    @Transactional(readOnly = true)
    public LeaveType requireDeductible(UUID leaveTypeId) {
        LeaveType type = leaveTypeRepository.findById(leaveTypeId)
                .orElseThrow(() -> new NoSuchElementException("Leave type not found: " + leaveTypeId));
        if (!type.isActive() || !type.isAnnualBalance()) {
            throw new IllegalArgumentException(type.getName() + " has no yearly paid balance to deduct from. Choose another leave type.");
        }
        return type;
    }

    /**
     * Employees whose balance does not cover their days, or who do not have the leave type. The balances are read in one query per leave year; only someone
     * who looks short is looked at again, with credits due by today brought up to date.
     */
    @Transactional
    public Set<UUID> shortOf(LeaveType type, Map<UUID, List<LocalDate>> datesByEmployee) {
        Map<Integer, Map<UUID, List<LocalDate>>> byYear = new HashMap<>();
        datesByEmployee.forEach((employee, dates) -> yearsOf(dates)
                .forEach((year, inYear) -> byYear.computeIfAbsent(year, y -> new LinkedHashMap<>()).put(employee, inYear)));
        Set<UUID> shortOf = new LinkedHashSet<>(datesByEmployee.keySet());
        shortOf.removeAll(eligibilityService.eligibleEmployees(datesByEmployee.keySet(), type));
        byYear.forEach((year, people) -> {
            Map<UUID, LeaveBalance> balances = balanceRepository.findByEmployeeUserIdInAndYear(people.keySet(), year).stream()
                    .filter(b -> type.getId().equals(b.getLeaveType().getId()))
                    .collect(Collectors.toMap(LeaveBalance::getEmployeeUserId, b -> b, (a, b) -> a));
            people.forEach((employee, dates) -> {
                if (shortOf.contains(employee)) return;
                LeaveBalance b = balances.get(employee);
                if (b != null && split(b, dates).isPresent()) return;
                if (leaveBalanceService.unlimitedOn(employee, type, dates.get(0))) return;
                if (split(leaveBalanceService.ensureBalance(employee, type, year), dates).isEmpty()) shortOf.add(employee);
            });
        });
        return shortOf;
    }

    /** Run locked: takes one day per date. False, with nothing booked for the year concerned, when the balance does not cover them. */
    @Transactional
    public boolean debit(UUID employeeId, UUID leaveTypeId, List<LocalDate> dates, UUID runId, UUID actorId) {
        LeaveType type = requireDeductible(leaveTypeId);
        for (Map.Entry<Integer, List<LocalDate>> e : yearsOf(dates).entrySet()) {
            List<LocalDate> inYear = e.getValue();
            if (leaveBalanceService.unlimitedOn(employeeId, type, inYear.get(0))) continue; // unlimited leave has no balance to reduce
            if (!eligibilityService.isEligible(employeeId, type)) return false;
            LeaveBalance b = leaveBalanceService.ensureBalance(employeeId, type, e.getKey());
            Optional<List<BigDecimal>> fromCarried = split(b, inYear);
            if (fromCarried.isEmpty()) return false;
            for (int i = 0; i < inYear.size(); i++) {
                LocalDate date = inYear.get(i);
                BigDecimal carried = fromCarried.get().get(i), current = BigDecimal.ONE.subtract(carried);
                b.setCarriedForwardUsedDays(b.getCarriedForwardUsedDays().add(carried));
                b.setUsedDays(b.getUsedDays().add(current));
                String note = "No attendance on " + date + ": deducted from leave in payroll";
                ledger.record(employeeId, type, e.getKey(), date, LeaveLedgerEntry.AVAILED, LeaveLedgerEntry.CARRIED, carried.negate(), SOURCE, runId, note, actorId);
                ledger.record(employeeId, type, e.getKey(), date, LeaveLedgerEntry.AVAILED, LeaveLedgerEntry.CURRENT, current.negate(), SOURCE, runId, note, actorId);
            }
            balanceRepository.save(b);
        }
        return true;
    }

    /** Run unlocked: everything the run took is given back to the bucket it came from. */
    @Transactional
    public void giveBack(UUID runId, UUID actorId) {
        record Key(UUID employee, UUID type, int year, String bucket) {}
        Map<Key, BigDecimal> taken = new LinkedHashMap<>();
        for (LeaveLedgerEntry e : ledgerRepository.findBySourceTypeAndSourceId(SOURCE, runId)) {
            taken.merge(new Key(e.getEmployeeUserId(), e.getLeaveTypeId(), e.getYear(), e.getBucket()), e.getDays().negate(), BigDecimal::add);
        }
        taken.forEach((k, days) -> {
            if (days.signum() <= 0) return; // already given back by an earlier unlock
            balanceRepository.findByEmployeeUserIdAndLeaveTypeIdAndYear(k.employee(), k.type(), k.year()).ifPresent(b -> {
                if (LeaveLedgerEntry.CARRIED.equals(k.bucket())) b.setCarriedForwardUsedDays(b.getCarriedForwardUsedDays().subtract(days).max(ZERO));
                else b.setUsedDays(b.getUsedDays().subtract(days));
                balanceRepository.save(b);
                ledger.record(k.employee(), b.getLeaveType(), k.year(), leaveBalanceService.today(), LeaveLedgerEntry.CANCELLED, k.bucket(), days,
                        SOURCE, runId, "Payroll unlocked: days deducted for no attendance given back", actorId);
            });
        });
    }

    private static Map<Integer, List<LocalDate>> yearsOf(Collection<LocalDate> dates) {
        Map<Integer, List<LocalDate>> out = new LinkedHashMap<>();
        dates.stream().sorted().forEach(d -> out.computeIfAbsent(LeaveBalanceService.leaveYearOf(d), y -> new ArrayList<>()).add(d));
        return out;
    }

    /**
     * How much of each date comes from carried-forward days (first, while they still cover the date); the rest of the day is
     * from the current year. Empty when the days credited so far do not cover all dates: payroll never takes a balance below zero.
     */
    static Optional<List<BigDecimal>> split(LeaveBalance b, List<LocalDate> dates) {
        BigDecimal carried = LeaveBalanceService.carriedForwardAvailable(b);
        BigDecimal current = b.getTotalDays().subtract(b.getUsedDays());
        LocalDate expires = b.getCarriedForwardExpiresOn();
        List<BigDecimal> out = new ArrayList<>();
        for (LocalDate date : dates) {
            BigDecimal fromCarried = expires == null || !date.isAfter(expires) ? carried.min(BigDecimal.ONE) : ZERO;
            BigDecimal fromCurrent = BigDecimal.ONE.subtract(fromCarried);
            if (fromCurrent.signum() > 0 && current.compareTo(fromCurrent) < 0) return Optional.empty();
            carried = carried.subtract(fromCarried);
            current = current.subtract(fromCurrent);
            out.add(fromCarried);
        }
        return Optional.of(out);
    }
}
