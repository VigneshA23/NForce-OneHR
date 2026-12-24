package com.nforce.onehr.service;

import com.nforce.onehr.dto.exit.ExitDtos.NoticeSettlementDto;
import com.nforce.onehr.entity.EmployeeCompensation;
import com.nforce.onehr.entity.ExitCase;
import com.nforce.onehr.entity.ExitSettings;
import com.nforce.onehr.entity.ExitSettlementLine;
import com.nforce.onehr.entity.LeaveBalance;
import com.nforce.onehr.entity.SalaryComponentType;
import com.nforce.onehr.entity.SalaryStructureComponent;
import com.nforce.onehr.repository.EmployeeCompensationRepository;
import com.nforce.onehr.repository.ExitSettingsRepository;
import com.nforce.onehr.repository.ExitSettlementLineRepository;
import com.nforce.onehr.repository.LeaveBalanceRepository;
import com.nforce.onehr.repository.SalaryStructureComponentRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * US-E06: notice served, shortfall and the buyout / recovery amount of an exit.
 *
 * <pre>
 *   served    = LWD - resignation date + 1
 *   shortfall = policy notice - served            (never negative; 0 means no recovery line)
 *   leave     = available leave of the configured type (when the policy allows) reduces the shortfall first,
 *               in half days, and the leave balance drops by the same amount
 *   recovery  = monthly Basic (or Gross, per policy) / days in the LWD's month x remaining shortfall days
 *   waived    = recovery 0, with the reason and approver recorded
 * </pre>
 * The result is stored on the case and handed to Final Settlement as one DEDUCTION line
 * ({@link ExitSettlementLine#NOTICE_RECOVERY}); no line exists when there is nothing to recover.
 */
@Service
@RequiredArgsConstructor
public class ExitNoticeService {

    public static final String BASIC = "BASIC";
    public static final String GROSS = "GROSS";
    private static final BigDecimal HALF = new BigDecimal("0.5");
    private static final BigDecimal TWELVE = BigDecimal.valueOf(12);

    private final ExitSettingsRepository settingsRepository;
    private final ExitSettlementLineRepository lineRepository;
    private final EmployeeCompensationRepository compensationRepository;
    private final SalaryStructureComponentRepository structureComponentRepository;
    private final SalaryStructureResolutionService resolutionService;
    private final LeaveBalanceRepository leaveBalanceRepository;

    /** The numbers behind one calculation; {@code leaveTypeId} / {@code leaveYear} are set only when leave was used. */
    public record Calc(int served, int policyNotice, int shortfall, BigDecimal leaveAdjusted, BigDecimal netShortfall,
                       String basis, BigDecimal perDayPay, BigDecimal recovery, boolean payMissing,
                       UUID leaveTypeId, Integer leaveYear) {}

    // ------------------------------------------------------------------ pure arithmetic

    /** Days of notice actually served, counting both the resignation date and the last working day. */
    public static int served(LocalDate resignationDate, LocalDate lwd) {
        return (int) Math.max(0, ChronoUnit.DAYS.between(resignationDate, lwd) + 1);
    }

    public static int shortfall(int policyNotice, int served) {
        return Math.max(0, policyNotice - served);
    }

    /** Leave is used in half days: 3.7 available covers 3.5. */
    public static BigDecimal roundDownToHalf(BigDecimal days) {
        if (days.signum() <= 0) return BigDecimal.ZERO;
        return days.divide(HALF, 0, RoundingMode.DOWN).multiply(HALF).setScale(1, RoundingMode.UNNECESSARY);
    }

    /** monthly pay / days in the LWD's month x shortfall days, to the paisa. */
    public static BigDecimal recovery(BigDecimal monthlyPay, BigDecimal shortfallDays, LocalDate lwd) {
        if (monthlyPay == null || shortfallDays.signum() <= 0) return BigDecimal.ZERO.setScale(2);
        int daysInMonth = YearMonth.from(lwd).lengthOfMonth();
        return monthlyPay.multiply(shortfallDays).divide(BigDecimal.valueOf(daysInMonth), 2, RoundingMode.HALF_UP);
    }

    // ------------------------------------------------------------------ calculation (no writes)

    /**
     * Calculates the position for {@code lwd}. Leave already adjusted on this case counts as available, so a
     * recalculation gives the same answer as the first calculation.
     */
    @Transactional(readOnly = true)
    public Calc calculate(ExitCase c, LocalDate lwd, boolean waived, boolean adjustLeave) {
        ExitSettings s = settings();
        int served = served(c.getResignationDate(), lwd);
        int shortfall = shortfall(c.getNoticeDays(), served);

        BigDecimal leave = BigDecimal.ZERO;
        UUID leaveTypeId = null;
        Integer leaveYear = null;
        if (!waived && adjustLeave && shortfall > 0 && s.isAllowLeaveAdjustment() && s.getLeaveAdjustTypeId() != null) {
            leaveYear = LeaveBalanceService.leaveYearOf(lwd); // YE-06
            BigDecimal available = roundDownToHalf(availableLeave(c, s.getLeaveAdjustTypeId(), leaveYear));
            leave = available.min(BigDecimal.valueOf(shortfall)).setScale(1, RoundingMode.UNNECESSARY);
            if (leave.signum() > 0) leaveTypeId = s.getLeaveAdjustTypeId(); else leaveYear = null;
        }
        BigDecimal net = BigDecimal.valueOf(shortfall).subtract(leave).setScale(1, RoundingMode.UNNECESSARY);

        String basis = GROSS.equals(s.getBuyoutBasis()) ? GROSS : BASIC;
        BigDecimal monthly = shortfall == 0 ? null : monthlyPay(c.getEmployeeUserId(), lwd, basis);
        boolean payMissing = shortfall > 0 && monthly == null;
        BigDecimal perDay = monthly == null ? null
                : monthly.divide(BigDecimal.valueOf(YearMonth.from(lwd).lengthOfMonth()), 2, RoundingMode.HALF_UP);
        BigDecimal recovery = waived ? BigDecimal.ZERO.setScale(2) : recovery(monthly, net, lwd);
        return new Calc(served, c.getNoticeDays(), shortfall, leave, net, basis, perDay, recovery, payMissing, leaveTypeId, leaveYear);
    }

    /** Monthly Basic or Gross (sum of the structure's earnings) in force on {@code on}; null with no salary structure. */
    BigDecimal monthlyPay(UUID employeeUserId, LocalDate on, String basis) {
        Optional<EmployeeCompensation> comp = compensationRepository.findByEmployeeIdAndEffectiveAt(employeeUserId, on);
        if (comp.isEmpty()) comp = compensationRepository.findByEmployeeIdAndEffectiveToIsNull(employeeUserId);
        if (comp.isEmpty() || comp.get().getStructure() == null) return null;
        List<SalaryStructureComponent> components = structureComponentRepository.findByStructureId(comp.get().getStructure().getId());
        Map<UUID, BigDecimal> annual = resolutionService.resolveAnnualValues(components, comp.get().getCtc());
        BigDecimal total = BigDecimal.ZERO;
        boolean found = false;
        for (SalaryStructureComponent sc : components) {
            if (sc.getComponent() == null) continue;
            boolean counts = BASIC.equals(basis)
                    ? sc.getComponent().getName().trim().equalsIgnoreCase("basic")
                    : SalaryComponentType.EARNING.equals(sc.getComponent().getType());
            if (counts) {
                total = total.add(annual.getOrDefault(sc.getId(), BigDecimal.ZERO));
                found = true;
            }
        }
        return found ? total.divide(TWELVE, 2, RoundingMode.HALF_UP) : null;
    }

    private BigDecimal availableLeave(ExitCase c, UUID leaveTypeId, int year) {
        Optional<LeaveBalance> b = leaveBalanceRepository.findByEmployeeUserIdAndLeaveTypeIdAndYear(c.getEmployeeUserId(), leaveTypeId, year);
        if (b.isEmpty()) return BigDecimal.ZERO;
        BigDecimal remaining = b.get().getTotalDays().subtract(b.get().getUsedDays());
        if (leaveTypeId.equals(c.getLeaveAdjustTypeId()) && Integer.valueOf(year).equals(c.getLeaveAdjustYear())) {
            remaining = remaining.add(c.getLeaveAdjustedDays());
        }
        return remaining;
    }

    // ------------------------------------------------------------------ apply / release

    /**
     * Calculates and stores the result on {@code c}, moves the leave balance and creates, updates or removes the
     * settlement line. {@code waive} needs a reason (when there is a shortfall); the approver is recorded.
     */
    @Transactional
    public Calc apply(ExitCase c, LocalDate lwd, boolean waive, String waiverReason, boolean adjustLeave, UUID actorId) {
        String reason = waiverReason == null || waiverReason.isBlank() ? null : waiverReason.trim();
        int shortfall = shortfall(c.getNoticeDays(), served(c.getResignationDate(), lwd));
        boolean waived = waive && shortfall > 0;
        if (waived && reason == null) {
            throw new IllegalArgumentException("A reason is required to waive the notice shortfall");
        }
        returnLeave(c);
        Calc calc = calculate(c, lwd, waived, adjustLeave);

        if (calc.leaveAdjusted().signum() > 0) {
            LeaveBalance b = leaveBalanceRepository.findByEmployeeUserIdAndLeaveTypeIdAndYear(
                    c.getEmployeeUserId(), calc.leaveTypeId(), calc.leaveYear()).orElseThrow();
            b.setUsedDays(b.getUsedDays().add(calc.leaveAdjusted()));
            leaveBalanceRepository.save(b);
        }
        c.setNoticeServedDays(calc.served());
        c.setShortfallDays(calc.shortfall());
        c.setLeaveAdjustedDays(calc.leaveAdjusted());
        c.setLeaveAdjustTypeId(calc.leaveTypeId());
        c.setLeaveAdjustYear(calc.leaveYear());
        c.setNetShortfallDays(calc.netShortfall());
        c.setBuyoutBasis(calc.basis());
        c.setPerDayPay(calc.perDayPay());
        c.setRecoveryAmount(calc.recovery());
        c.setPayMissing(calc.payMissing());
        c.setShortfallWaived(waived);
        c.setWaiverReason(waived ? reason : null);
        c.setWaivedBy(waived ? actorId : null);
        c.setWaivedAt(waived ? LocalDateTime.now() : null);
        c.setNoticeCalculatedAt(LocalDateTime.now());
        syncLine(c, calc.recovery());
        return calc;
    }

    /** The exit was withdrawn: leave goes back, the settlement line is removed and the calculation cleared. */
    @Transactional
    public void release(ExitCase c) {
        returnLeave(c);
        c.setNoticeServedDays(null);
        c.setShortfallDays(null);
        c.setNetShortfallDays(null);
        c.setBuyoutBasis(null);
        c.setPerDayPay(null);
        c.setRecoveryAmount(BigDecimal.ZERO);
        c.setPayMissing(false);
        c.setShortfallWaived(false);
        c.setWaiverReason(null);
        c.setWaivedBy(null);
        c.setWaivedAt(null);
        c.setNoticeCalculatedAt(null);
        syncLine(c, BigDecimal.ZERO);
    }

    private void returnLeave(ExitCase c) {
        if (c.getLeaveAdjustedDays() != null && c.getLeaveAdjustedDays().signum() > 0 && c.getLeaveAdjustTypeId() != null) {
            leaveBalanceRepository.findByEmployeeUserIdAndLeaveTypeIdAndYear(
                    c.getEmployeeUserId(), c.getLeaveAdjustTypeId(), c.getLeaveAdjustYear()).ifPresent(b -> {
                b.setUsedDays(b.getUsedDays().subtract(c.getLeaveAdjustedDays()).max(BigDecimal.ZERO));
                leaveBalanceRepository.save(b);
            });
        }
        c.setLeaveAdjustedDays(BigDecimal.ZERO);
        c.setLeaveAdjustTypeId(null);
        c.setLeaveAdjustYear(null);
    }

    private void syncLine(ExitCase c, BigDecimal amount) {
        Optional<ExitSettlementLine> existing = lineRepository.findByCaseIdAndLineType(c.getId(), ExitSettlementLine.NOTICE_RECOVERY);
        if (amount.signum() <= 0) {
            existing.ifPresent(lineRepository::delete);
            return;
        }
        ExitSettlementLine line = existing.orElseGet(() -> ExitSettlementLine.builder()
                .caseId(c.getId()).lineType(ExitSettlementLine.NOTICE_RECOVERY).build());
        line.setAmount(amount);
        line.setDescription("Notice period recovery - " + c.getNetShortfallDays().stripTrailingZeros().toPlainString()
                + " day(s) short of " + c.getNoticeDays() + " days notice");
        lineRepository.save(line);
    }

    // ------------------------------------------------------------------ dto

    /** The stored calculation of a case; null until HR has approved the exit. */
    public static NoticeSettlementDto toDto(ExitCase c, String waivedByName) {
        if (c.getNoticeCalculatedAt() == null || c.getNoticeServedDays() == null) return null;
        return new NoticeSettlementDto(c.getNoticeServedDays(), c.getNoticeDays(), c.getShortfallDays(),
                c.getLeaveAdjustedDays(), c.getNetShortfallDays(), c.getBuyoutBasis(), c.getPerDayPay(), c.getRecoveryAmount(),
                c.isShortfallWaived(), c.getWaiverReason(), waivedByName, c.getWaivedAt(), c.isPayMissing());
    }

    public static NoticeSettlementDto toDto(Calc k, boolean waived, String reason) {
        return new NoticeSettlementDto(k.served(), k.policyNotice(), k.shortfall(), k.leaveAdjusted(), k.netShortfall(),
                k.basis(), k.perDayPay(), k.recovery(), waived, reason, null, null, k.payMissing());
    }

    private ExitSettings settings() {
        return settingsRepository.findById(ExitSettings.SINGLETON_ID).orElseGet(() -> ExitSettings.builder().build());
    }
}
