package com.nforce.onehr.service;

import com.nforce.onehr.dto.payroll.StatutoryStepDtos.*;
import com.nforce.onehr.entity.*;
import com.nforce.onehr.repository.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * PRK-05 — the Statutory override step for one payroll run: the overrides of the run's own cycle, per type (PT, ESI, PF,
 * TDS, LWF). They live in {@code statutory_deduction_overrides}, keyed by employee, type and cycle (not by run), so they
 * survive every Process Payroll; clearing one goes back to the calculated amount, or zero for TDS and LWF.
 * Process Payroll turns them into payslip lines (see {@link StatutoryDeductionService}).
 */
@Service
@RequiredArgsConstructor
public class PayrollRunStatutoryOverrideService {

    /** Rule types of the step, in sub-step order. */
    public static final List<String> TYPES = List.of("PROFESSIONAL_TAX", "ESI", "PF", "TDS", "LWF");
    private static final Set<String> HAS_FORMULA = Set.of("PROFESSIONAL_TAX", "ESI", "PF");
    private static final Set<String> HAS_EMPLOYER_SIDE = Set.of("PF", "ESI", "LWF");

    private final PayrollRunRepository runRepository;
    private final StatutoryDeductionOverrideRepository overrideRepository;
    private final EmployeeRepository employeeRepository;
    private final PayslipRepository payslipRepository;
    private final PayslipLineItemRepository lineItemRepository;
    private final StatutoryOverrideService overrideService;
    private final StatutoryDeductionService deductionService;
    private final UserRepository userRepository;
    private final AuditService auditService;
    private final AuditSnapshotSerializer auditSnapshot;
    private final PayrollRunStepService stepService;
    private final TaxSettingsService taxSettings;
    private final PayrollRunEligibilityService eligibilityService;

    @Transactional(readOnly = true)
    public OverridePage list(UUID runId, String ruleType, String q, int page, int size) {
        PayrollRun run = requireRun(runId);
        requireType(ruleType);
        // Overrides are kept per employee and cycle; another pay group's people belong to that group's own run.
        Set<UUID> covered = new HashSet<>(eligibilityService.eligibleEmployeeIds(run));
        List<StatutoryDeductionOverride> overrides = overrideRepository.findByRuleTypeAndCycleStartAndCycleEnd(ruleType, run.getCycleStart(), run.getCycleEnd())
                .stream().filter(o -> covered.contains(o.getEmployeeId())).toList();
        Map<UUID, Employee> people = employeeRepository.findAllById(overrides.stream().map(StatutoryDeductionOverride::getEmployeeId).toList()).stream()
                .collect(Collectors.toMap(Employee::getUserId, Function.identity(), (a, b) -> a));
        String needle = q == null ? "" : q.trim().toLowerCase();
        List<StatutoryDeductionOverride> matching = overrides.stream()
                .filter(o -> {
                    Employee e = people.get(o.getEmployeeId());
                    return needle.isEmpty() || (e != null && ((e.getFullName() != null && e.getFullName().toLowerCase().contains(needle))
                            || (e.getEmployeeCode() != null && e.getEmployeeCode().toLowerCase().contains(needle))));
                })
                .sorted(Comparator.comparing((StatutoryDeductionOverride o) -> {
                    Employee e = people.get(o.getEmployeeId());
                    return e == null || e.getFullName() == null ? "" : e.getFullName().toLowerCase();
                }))
                .toList();
        int safeSize = Math.max(1, Math.min(size, 100));
        int from = Math.min(Math.max(0, page) * safeSize, matching.size());
        List<OverrideRow> rows = matching.subList(from, Math.min(from + safeSize, matching.size())).stream()
                .map(o -> toRow(run, ruleType, o, people.get(o.getEmployeeId()))).toList();
        return new OverridePage(rows, matching.size(), Math.max(0, page), safeSize);
    }

    /** The calculated amounts for one employee, for the Add / Edit form. */
    @Transactional(readOnly = true)
    public Preview preview(UUID runId, String ruleType, UUID employeeId) {
        PayrollRun run = requireRun(runId);
        requireType(ruleType);
        Employee e = employeeRepository.findById(employeeId).orElseThrow(() -> new NoSuchElementException("Employee not found"));
        Basis basis = basis(run, e);
        if (basis == null) return new Preview(null, null, null, "No compensation effective for this employee in this cycle");
        Calc c = calc(run, ruleType, e, basis);
        return new Preview(basis.gross, c.employee, c.employer, null);
    }

    @Transactional
    public OverrideRow save(UUID runId, String ruleType, SaveOverrideRequest req, String actorEmail) {
        PayrollRun run = requireEditableRun(runId);
        requireType(ruleType);
        if (req.getComment() == null || req.getComment().isBlank()) throw new IllegalArgumentException("A comment is required for every override");
        if (req.getEmployeeAmount() == null && req.getEmployerAmount() == null) throw new IllegalArgumentException("Enter an amount to override");
        if (req.getEmployerAmount() != null && !HAS_EMPLOYER_SIDE.contains(ruleType)) throw new IllegalArgumentException("There is no employer amount for " + ruleType);
        if (!HAS_FORMULA.contains(ruleType) && req.getEmployeeAmount() == null) throw new IllegalArgumentException("Enter the " + ruleType + " amount to deduct");
        if ((req.getEmployeeAmount() != null && req.getEmployeeAmount().signum() < 0) || (req.getEmployerAmount() != null && req.getEmployerAmount().signum() < 0)) {
            throw new IllegalArgumentException("Amounts cannot be negative");
        }
        Employee e = employeeRepository.findById(req.getEmployeeId()).orElseThrow(() -> new NoSuchElementException("Employee not found"));
        if (!eligibilityService.eligibleEmployeeIds(run).contains(e.getUserId())) {
            throw new IllegalArgumentException("This payroll does not pay this employee: they are not in its pay group or were not employed in the cycle");
        }
        if (e.getLocation() == null || e.getLocation().getCountry() == null) {
            throw new IllegalArgumentException("Employee has no Location/country set — can't key a statutory override without one");
        }
        User actor = userRepository.findByEmail(actorEmail).orElseThrow(() -> new IllegalStateException("Actor not found"));
        StatutoryDeductionOverride row = overrideRepository
                .findByEmployeeIdAndRuleTypeAndCycleStartAndCycleEnd(e.getUserId(), ruleType, run.getCycleStart(), run.getCycleEnd())
                .orElseGet(() -> StatutoryDeductionOverride.builder().employeeId(e.getUserId()).country(e.getLocation().getCountry())
                        .ruleType(ruleType).cycleStart(run.getCycleStart()).cycleEnd(run.getCycleEnd()).build());
        String before = row.getId() == null ? null : auditSnapshot.toJson(snapshot(row));
        row.setOverrideAmount(req.getEmployeeAmount());
        row.setEmployerOverrideAmount(req.getEmployerAmount());
        row.setOverrideReason(req.getComment().trim());
        row.setOverriddenBy(actor.getId());
        row.setOverriddenAt(LocalDateTime.now());
        row = overrideRepository.save(row);
        auditService.log(actor.getId(), "STATUTORY_DEDUCTION_OVERRIDDEN", row.getId(), before, auditSnapshot.toJson(snapshot(row)));
        stepService.touchAs(runId, PayrollRunStep.OVERRIDE, actorEmail);
        return toRow(run, ruleType, row, e);
    }

    @Transactional
    public void clear(UUID runId, String ruleType, UUID employeeId, String actorEmail) {
        PayrollRun run = requireEditableRun(runId);
        requireType(ruleType);
        overrideRepository.findByEmployeeIdAndRuleTypeAndCycleStartAndCycleEnd(employeeId, ruleType, run.getCycleStart(), run.getCycleEnd())
                .ifPresent(row -> {
                    User actor = userRepository.findByEmail(actorEmail).orElseThrow(() -> new IllegalStateException("Actor not found"));
                    auditService.log(actor.getId(), "STATUTORY_DEDUCTION_OVERRIDE_CLEARED", row.getId(), auditSnapshot.toJson(snapshot(row)), null);
                    overrideRepository.delete(row);
                    stepService.touchAs(runId, PayrollRunStep.OVERRIDE, actorEmail);
                });
    }

    // ------------------------------------------------------------------ helpers

    private record Basis(BigDecimal gross, BigDecimal basic) {}
    private record Calc(BigDecimal employee, BigDecimal employer) {}

    /** The employee's gross and Basic for the cycle: the run's own payslip when it has one, else the salary structure at full pay. */
    private Basis basis(PayrollRun run, Employee e) {
        Optional<Payslip> payslip = payslipRepository.findByPayrollRunIdAndEmployeeId(run.getId(), e.getUserId());
        if (payslip.isPresent()) {
            BigDecimal basic = lineItemRepository.findByPayslipId(payslip.get().getId()).stream()
                    .filter(l -> "Basic".equalsIgnoreCase(l.getComponentName())).map(PayslipLineItem::getAmount).findFirst().orElse(BigDecimal.ZERO);
            return new Basis(payslip.get().getGrossPay(), basic);
        }
        return overrideService.payBasis(e.getUserId(), run.getCycleEnd()).map(b -> new Basis(b.gross(), b.basic())).orElse(null);
    }

    private Calc calc(PayrollRun run, String ruleType, Employee e, Basis basis) {
        if (basis == null || e.getLocation() == null || e.getLocation().getCountry() == null) return new Calc(null, null);
        String country = e.getLocation().getCountry();
        BigDecimal employee = HAS_FORMULA.contains(ruleType)
                ? deductionService.previewFormulaAmount(country, ruleType, basis.basic, basis.gross, run.getCycleEnd()).orElse(null) : null;
        BigDecimal employer = deductionService.previewEmployerFormulaAmount(country, ruleType, basis.basic, basis.gross, run.getCycleEnd()).orElse(null);
        return new Calc(employee, employer);
    }

    private OverrideRow toRow(PayrollRun run, String ruleType, StatutoryDeductionOverride o, Employee e) {
        Basis basis = e == null ? null : basis(run, e);
        Calc c = e == null ? new Calc(null, null) : calc(run, ruleType, e, basis);
        boolean employerSide = HAS_EMPLOYER_SIDE.contains(ruleType);
        return new OverrideRow(o.getEmployeeId(), e == null ? null : e.getEmployeeCode(), e == null ? "Unknown" : e.getFullName(),
                basis == null ? null : basis.gross, c.employee, o.getOverrideAmount(),
                employerSide ? c.employer : null, employerSide ? o.getEmployerOverrideAmount() : null,
                run.getCycleStart(), o.getOverrideReason());
    }

    private Map<String, Object> snapshot(StatutoryDeductionOverride r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("ruleType", r.getRuleType());
        m.put("overrideAmount", r.getOverrideAmount());
        m.put("employerOverrideAmount", r.getEmployerOverrideAmount());
        m.put("overrideReason", r.getOverrideReason());
        return m;
    }

    private void requireType(String ruleType) {
        if (!TYPES.contains(ruleType)) throw new IllegalArgumentException("Unknown statutory type: " + ruleType);
        if ("PROFESSIONAL_TAX".equals(ruleType) && !taxSettings.professionalTaxEnabled()) {
            throw new IllegalStateException("Professional Tax is switched off in the tax settings");
        }
    }

    private PayrollRun requireRun(UUID runId) {
        return runRepository.findById(runId).orElseThrow(() -> new NoSuchElementException("Payroll run not found"));
    }

    private PayrollRun requireEditableRun(UUID runId) {
        PayrollRun run = requireRun(runId);
        if (!PayrollRunStatus.isEditable(run.getStatus())) throw new IllegalStateException("This run is LOCKED — unlock it to change statutory overrides");
        return run;
    }
}
