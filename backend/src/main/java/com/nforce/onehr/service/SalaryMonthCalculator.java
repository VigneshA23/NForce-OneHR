package com.nforce.onehr.service;

import com.nforce.onehr.entity.EmployeeCompensation;
import com.nforce.onehr.entity.SalaryCalculationType;
import com.nforce.onehr.entity.SalaryComponent;
import com.nforce.onehr.entity.SalaryComponentType;
import com.nforce.onehr.entity.SalaryStructureComponent;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * The salary structure's share of one payslip. When the salary changes inside the cycle the month is split by days:
 * the old salary for the days before the effective date and the new one from it. Pure arithmetic, no lookups.
 */
final class SalaryMonthCalculator {

    static final Set<String> EARNING_TYPES = Set.of(
            SalaryComponentType.EARNING, SalaryComponentType.AD_HOC_EARNING, SalaryComponentType.REIMBURSEMENT);
    static final Set<String> DEDUCTION_TYPES = Set.of(
            SalaryComponentType.DEDUCTION, SalaryComponentType.AD_HOC_DEDUCTION);
    private static final BigDecimal MONTHS_PER_YEAR = BigDecimal.valueOf(12);

    private SalaryMonthCalculator() {}

    /** Consecutive employed days paid at the same salary. */
    record Span(EmployeeCompensation compensation, LocalDate from, LocalDate to) {
        int days() {
            return (int) ChronoUnit.DAYS.between(from, to) + 1;
        }
    }

    /**
     * One salary's part of the month: {@code factor} scales the components that are prorated (days worked / cycle
     * days), {@code share} the ones that are not (this part's share of the employed days; 1 for the whole month).
     */
    record Part(List<SalaryStructureComponent> components, Map<UUID, BigDecimal> annualByComponentId,
                BigDecimal factor, BigDecimal share) {}

    record Line(SalaryComponent component, BigDecimal amount, boolean prorated) {}

    /** The structure's lines (employer contributions left out), with the totals the statutory rules read. */
    record Month(List<Line> lines, BigDecimal gross, BigDecimal deductions, BigDecimal basic) {}

    /**
     * The salaries in force on each day of [from, to], oldest first. {@code compensations} may hold rows outside the
     * range, in any order. Days before the first salary are paid at the first one (as before the split existed), and a
     * new row with the same CTC and structure continues the same span.
     */
    static List<Span> spans(List<EmployeeCompensation> compensations, LocalDate from, LocalDate to) {
        List<EmployeeCompensation> rows = compensations.stream()
                .sorted(Comparator.comparing(EmployeeCompensation::getEffectiveFrom,
                        Comparator.nullsFirst(Comparator.naturalOrder())))
                .toList();
        List<Span> spans = new ArrayList<>();
        if (rows.isEmpty() || to.isBefore(from)) return spans;
        EmployeeCompensation current = rows.get(0);
        LocalDate start = from;
        for (EmployeeCompensation next : rows.subList(1, rows.size())) {
            LocalDate changesOn = next.getEffectiveFrom();
            if (changesOn != null && changesOn.isAfter(to)) break;
            if (!sameSalary(current, next) && changesOn != null && changesOn.isAfter(start)) {
                spans.add(new Span(current, start, changesOn.minusDays(1)));
                start = changesOn;
            }
            current = next;
        }
        spans.add(new Span(current, start, to));
        return spans;
    }

    private static boolean sameSalary(EmployeeCompensation a, EmployeeCompensation b) {
        return a.getCtc().compareTo(b.getCtc()) == 0
                && a.getStructure() != null && b.getStructure() != null && a.getStructure().getId() != null
                && a.getStructure().getId().equals(b.getStructure().getId());
    }

    /**
     * Shares {@code total} loss of pay days between the spans. Days with a known date are charged at that day's salary;
     * the rest (an override, a leave debt) is spread over the spans by their length. When the total is lower than the
     * dated days (an override reduced it) the dated days are scaled down. No span loses more days than it has.
     */
    static List<BigDecimal> splitLop(List<Span> spans, BigDecimal total, Map<LocalDate, BigDecimal> dated) {
        List<BigDecimal> known = new ArrayList<>();
        BigDecimal knownTotal = BigDecimal.ZERO;
        int allDays = 0;
        for (Span s : spans) {
            BigDecimal d = dated.entrySet().stream()
                    .filter(e -> !e.getKey().isBefore(s.from()) && !e.getKey().isAfter(s.to()))
                    .map(Map.Entry::getValue).reduce(BigDecimal.ZERO, BigDecimal::add);
            known.add(d);
            knownTotal = knownTotal.add(d);
            allDays += s.days();
        }
        List<BigDecimal> out = new ArrayList<>();
        BigDecimal given = BigDecimal.ZERO;
        boolean scaleDown = knownTotal.signum() > 0 && total.compareTo(knownTotal) < 0;
        BigDecimal undated = scaleDown ? BigDecimal.ZERO : total.subtract(knownTotal);
        for (int i = 0; i < spans.size(); i++) {
            BigDecimal days;
            if (i == spans.size() - 1) {
                days = total.subtract(given);
            } else if (scaleDown) {
                days = known.get(i).multiply(total).divide(knownTotal, 10, RoundingMode.HALF_UP);
            } else {
                days = known.get(i).add(undated.multiply(BigDecimal.valueOf(spans.get(i).days()))
                        .divide(BigDecimal.valueOf(allDays), 10, RoundingMode.HALF_UP));
            }
            out.add(days);
            given = given.add(days);
        }
        // A span cannot lose more days than it has: the excess moves to the others.
        BigDecimal excess = BigDecimal.ZERO;
        for (int i = 0; i < out.size(); i++) {
            BigDecimal max = BigDecimal.valueOf(spans.get(i).days());
            if (out.get(i).compareTo(max) > 0) {
                excess = excess.add(out.get(i).subtract(max));
                out.set(i, max);
            }
        }
        for (int i = 0; i < out.size() && excess.signum() > 0; i++) {
            BigDecimal room = BigDecimal.valueOf(spans.get(i).days()).subtract(out.get(i)).min(excess);
            out.set(i, out.get(i).add(room));
            excess = excess.subtract(room);
        }
        return out;
    }

    /**
     * Monthly amount per component in whole rupees (CTC calculator / payslip template). Each line is annual / 12,
     * scaled by its part of the month, summed over the parts and rounded half-up once; the BALANCING_REMAINDER earning
     * (Special Allowance) then absorbs the rounding so total earnings equal the exact monthly gross rounded once, never
     * drifting a rupee from the calculator's Gross.
     */
    static Month month(List<Part> parts) {
        Map<String, SalaryComponent> componentByName = new LinkedHashMap<>();
        Map<String, BigDecimal> exactByName = new LinkedHashMap<>();
        String remainder = null;
        // Latest salary first, so its component order (and its balancing component) wins.
        for (int i = parts.size() - 1; i >= 0; i--) {
            Part part = parts.get(i);
            String partRemainder = null;
            for (SalaryStructureComponent sc : part.components()) {
                SalaryComponent catalog = sc.getComponent();
                BigDecimal exact = part.annualByComponentId().get(sc.getId()).divide(MONTHS_PER_YEAR, 6, RoundingMode.HALF_UP)
                        .multiply(catalog.isProrateOnLop() ? part.factor() : part.share());
                componentByName.putIfAbsent(catalog.getName(), catalog);
                exactByName.merge(catalog.getName(), exact, BigDecimal::add);
                if (EARNING_TYPES.contains(catalog.getType()) && SalaryCalculationType.BALANCING_REMAINDER.equals(sc.getCalcType())) {
                    partRemainder = catalog.getName();
                }
            }
            if (remainder == null) remainder = partRemainder;
        }

        BigDecimal exactEarnings = BigDecimal.ZERO;
        BigDecimal roundedEarnings = BigDecimal.ZERO;
        Map<String, BigDecimal> rounded = new LinkedHashMap<>();
        for (Map.Entry<String, BigDecimal> e : exactByName.entrySet()) {
            BigDecimal amount = e.getValue().setScale(0, RoundingMode.HALF_UP).setScale(2);
            rounded.put(e.getKey(), amount);
            if (EARNING_TYPES.contains(componentByName.get(e.getKey()).getType())) {
                exactEarnings = exactEarnings.add(e.getValue());
                roundedEarnings = roundedEarnings.add(amount);
            }
        }
        if (remainder != null) {
            rounded.merge(remainder, exactEarnings.setScale(0, RoundingMode.HALF_UP).subtract(roundedEarnings), BigDecimal::add);
        }

        List<Line> lines = new ArrayList<>();
        BigDecimal gross = BigDecimal.ZERO;
        BigDecimal deductions = BigDecimal.ZERO;
        BigDecimal basic = BigDecimal.ZERO;
        for (Map.Entry<String, BigDecimal> e : rounded.entrySet()) {
            SalaryComponent catalog = componentByName.get(e.getKey());
            // CONTRIBUTION-type structure components (Employer PF, Gratuity) exist only so that
            // SalaryStructureResolutionService can carve them out of Gross. They are never payslip lines: Gratuity is a
            // provision, and Employer PF gets its own line from StatutoryDeductionService.
            if (SalaryComponentType.CONTRIBUTION.equals(catalog.getType())) continue;
            lines.add(new Line(catalog, e.getValue(), catalog.isProrateOnLop()));
            if (EARNING_TYPES.contains(catalog.getType())) gross = gross.add(e.getValue());
            else if (DEDUCTION_TYPES.contains(catalog.getType())) deductions = deductions.add(e.getValue());
            if ("Basic".equalsIgnoreCase(catalog.getName())) basic = e.getValue();
        }
        return new Month(lines, gross, deductions, basic);
    }
}
