package com.nforce.onehr.service;

import com.nforce.onehr.entity.*;
import com.nforce.onehr.service.SalaryMonthCalculator.*;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** A 30 day June. Every figure below can be checked by hand. */
class SalaryMonthCalculatorTest {

    private static final LocalDate FROM = LocalDate.of(2026, 6, 1);
    private static final LocalDate TO = LocalDate.of(2026, 6, 30);
    private static final SalaryStructure STRUCTURE = SalaryStructure.builder().id(UUID.randomUUID()).name("A").build();

    private static EmployeeCompensation salary(String ctc, LocalDate from) {
        return EmployeeCompensation.builder().id(UUID.randomUUID()).structure(STRUCTURE).ctc(new BigDecimal(ctc)).effectiveFrom(from).build();
    }

    private static List<Integer> days(List<Span> spans) {
        return spans.stream().map(Span::days).toList();
    }

    private static void assertAmounts(List<String> expected, List<BigDecimal> actual) {
        assertEquals(expected.size(), actual.size());
        for (int i = 0; i < expected.size(); i++) {
            assertEquals(0, new BigDecimal(expected.get(i)).compareTo(actual.get(i).setScale(4, java.math.RoundingMode.HALF_UP)), actual.toString());
        }
    }

    // ── which salary covers which days ──

    @Test
    void spans_severalChangesInOneCycle() {
        List<Span> spans = SalaryMonthCalculator.spans(List.of(salary("900000", LocalDate.of(2026, 6, 21)),
                salary("600000", LocalDate.of(2025, 1, 1)), salary("720000", LocalDate.of(2026, 6, 11))), FROM, TO);

        assertEquals(List.of(10, 10, 10), days(spans));
        assertEquals(new BigDecimal("600000"), spans.get(0).compensation().getCtc());
        assertEquals(new BigDecimal("900000"), spans.get(2).compensation().getCtc());
    }

    @Test
    void spans_changeOnTheFirstOrAfterTheLastDay_isNoSplit() {
        EmployeeCompensation old = salary("600000", LocalDate.of(2025, 1, 1));
        List<Span> first = SalaryMonthCalculator.spans(List.of(old, salary("720000", FROM)), FROM, TO);
        assertEquals(List.of(30), days(first));
        assertEquals(new BigDecimal("720000"), first.get(0).compensation().getCtc());

        List<Span> next = SalaryMonthCalculator.spans(List.of(old, salary("720000", TO.plusDays(1))), FROM, TO);
        assertEquals(List.of(30), days(next));
        assertEquals(new BigDecimal("600000"), next.get(0).compensation().getCtc());

        assertEquals(List.of(29, 1), days(SalaryMonthCalculator.spans(List.of(old, salary("720000", TO)), FROM, TO)));
    }

    @Test
    void spans_sameSalaryEnteredAgain_isNoSplit() {
        assertEquals(List.of(30), days(SalaryMonthCalculator.spans(
                List.of(salary("600000", LocalDate.of(2025, 1, 1)), salary("600000", LocalDate.of(2026, 6, 16))), FROM, TO)));
    }

    @Test
    void spans_joinerAndLeaver_onlyTheirOwnDays_andDaysBeforeTheFirstSalaryArePaidAtIt() {
        assertEquals(List.of(6, 5), days(SalaryMonthCalculator.spans(List.of(salary("600000", LocalDate.of(2025, 1, 1)),
                salary("720000", LocalDate.of(2026, 6, 16))), LocalDate.of(2026, 6, 10), LocalDate.of(2026, 6, 20))));
        List<Span> joiner = SalaryMonthCalculator.spans(List.of(salary("600000", LocalDate.of(2026, 6, 12))), LocalDate.of(2026, 6, 10), TO);
        assertEquals(List.of(21), days(joiner));
    }

    // ── loss of pay over the two salaries ──

    @Test
    void splitLop_datedDaysGoToTheirSalary_theRestBySpanLength_andOverridesScale() {
        List<Span> spans = SalaryMonthCalculator.spans(List.of(salary("600000", LocalDate.of(2025, 1, 1)), salary("900000", LocalDate.of(2026, 6, 11))), FROM, TO);
        Map<LocalDate, BigDecimal> dated = Map.of(LocalDate.of(2026, 6, 10), new BigDecimal("0.5"), LocalDate.of(2026, 6, 11), BigDecimal.ONE);

        assertAmounts(List.of("0.5", "1"), SalaryMonthCalculator.splitLop(spans, new BigDecimal("1.5"), dated));
        // three more days without a date (a leave debt): 10 / 20 days
        assertAmounts(List.of("1.5", "3"), SalaryMonthCalculator.splitLop(spans, new BigDecimal("4.5"), dated));
        // HR lowered the loss of pay to half of what the dates say
        assertAmounts(List.of("0.25", "0.5"), SalaryMonthCalculator.splitLop(spans, new BigDecimal("0.75"), dated));
        // nothing dated, a whole month lost: never more than the span has
        assertAmounts(List.of("10", "20"), SalaryMonthCalculator.splitLop(spans, new BigDecimal("30"), Map.of()));
    }

    // ── the month itself ──

    private static SalaryStructureComponent component(String name, String calcType, boolean prorated) {
        return SalaryStructureComponent.builder().id(UUID.randomUUID()).calcType(calcType)
                .component(SalaryComponent.builder().id(UUID.randomUUID()).name(name).type(SalaryComponentType.EARNING).prorateOnLop(prorated).build()).build();
    }

    @Test
    void month_twoStructures_addsUpComponentsByName_andKeepsTheRupeeTotal() {
        SalaryStructureComponent basicA = component("Basic", SalaryCalculationType.PERCENT_OF_GROSS, true);
        SalaryStructureComponent specialA = component("Special Allowance", SalaryCalculationType.BALANCING_REMAINDER, true);
        SalaryStructureComponent basicB = component("Basic", SalaryCalculationType.PERCENT_OF_GROSS, true);
        SalaryStructureComponent hraB = component("HRA", SalaryCalculationType.FIXED, true);
        SalaryStructureComponent specialB = component("Special Allowance", SalaryCalculationType.BALANCING_REMAINDER, true);
        BigDecimal third = BigDecimal.ONE.divide(new BigDecimal("3"), 10, java.math.RoundingMode.HALF_UP);
        BigDecimal twoThirds = BigDecimal.ONE.subtract(third);

        // 10 days at 50,000 (Basic 25,000) and 20 days at 70,000 (Basic 28,000, HRA 14,000)
        Month month = SalaryMonthCalculator.month(List.of(
                new Part(List.of(basicA, specialA), Map.of(basicA.getId(), new BigDecimal("300000"), specialA.getId(), new BigDecimal("300000")), third, third),
                new Part(List.of(basicB, hraB, specialB), Map.of(basicB.getId(), new BigDecimal("336000"), hraB.getId(), new BigDecimal("168000"),
                        specialB.getId(), new BigDecimal("336000")), twoThirds, twoThirds)));

        // 16,666.67 + 46,666.67 = 63,333.33; Basic 8,333.33 + 18,666.67 = 27,000; HRA 9,333.33
        assertEquals(new BigDecimal("63333.00"), month.gross());
        assertEquals(new BigDecimal("27000.00"), month.basic());
        Map<String, BigDecimal> byName = month.lines().stream().collect(java.util.stream.Collectors.toMap(l -> l.component().getName(), Line::amount));
        assertEquals(Map.of("Basic", new BigDecimal("27000.00"), "HRA", new BigDecimal("9333.00"), "Special Allowance", new BigDecimal("27000.00")), byName);
        assertEquals(month.gross(), byName.values().stream().reduce(BigDecimal.ZERO, BigDecimal::add));
    }

    @Test
    void month_componentThatIsNotProrated_isPaidInFullOnce_overTwoSalaries() {
        SalaryStructureComponent phone = component("Phone", SalaryCalculationType.FIXED, false);
        BigDecimal half = new BigDecimal("0.5");
        Month month = SalaryMonthCalculator.month(List.of(
                new Part(List.of(phone), Map.of(phone.getId(), new BigDecimal("12000")), new BigDecimal("0.4"), half),
                new Part(List.of(phone), Map.of(phone.getId(), new BigDecimal("12000")), half, half)));

        assertEquals(new BigDecimal("1000.00"), month.gross());
    }
}
