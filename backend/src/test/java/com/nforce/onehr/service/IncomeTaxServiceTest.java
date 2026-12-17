package com.nforce.onehr.service;

import com.nforce.onehr.service.IncomeTaxService.Rules;
import com.nforce.onehr.service.IncomeTaxService.Slab;
import com.nforce.onehr.service.IncomeTaxService.Tax;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import com.nforce.onehr.entity.SalaryComponent;
import com.nforce.onehr.repository.SalaryComponentRepository;
import java.util.Set;
import java.util.UUID;
import com.nforce.onehr.entity.PayslipLineItem;
import com.nforce.onehr.entity.SalaryComponentType;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Edge values around the New Regime slabs (FY 2025-26 seed): 4L, 12L (87A threshold), 24L, 50L (surcharge). */
class IncomeTaxServiceTest {

    private static BigDecimal d(String v) { return new BigDecimal(v); }

    private static final Rules NEW = new Rules(
            List.of(new Slab(d("0"), d("400000"), d("0")), new Slab(d("400000"), d("800000"), d("0.05")),
                    new Slab(d("800000"), d("1200000"), d("0.10")), new Slab(d("1200000"), d("1600000"), d("0.15")),
                    new Slab(d("1600000"), d("2000000"), d("0.20")), new Slab(d("2000000"), d("2400000"), d("0.25")),
                    new Slab(d("2400000"), null, d("0.30"))),
            d("75000"), d("1200000"), d("60000"), d("0.04"),
            List.of(new Slab(d("5000000"), null, d("0.10")), new Slab(d("10000000"), null, d("0.15"))));

    private static Tax tax(String income) { return IncomeTaxService.compute(NEW, d(income)); }

    @Test void nothingDueUpToFourLakh() { assertEquals(0, tax("400000").netPayable().intValue()); }

    @Test void oneRupeeOverFourLakhIsRebatedAway() { assertEquals(0, tax("400001").netPayable().intValue()); }

    @Test void exactlyTwelveLakhGetsFullRebate() {
        Tax t = tax("1200000");
        assertEquals(0, d("60000").compareTo(t.slabTotal()));
        assertEquals(0, d("60000").compareTo(t.rebate()));
        assertEquals(0, t.netPayable().intValue());
    }

    @Test void oneRupeeOverTwelveLakhLosesRebate() {
        // slab tax 60,000.15, plus 4% cess = 62,400.156 -> 62,400
        assertEquals(62400, tax("1200001").netPayable().intValue());
    }

    @Test void twentyFourLakhPlusCess() {
        // 0 + 20000 + 40000 + 60000 + 80000 + 100000 = 300,000; cess 12,000
        assertEquals(312000, tax("2400000").netPayable().intValue());
    }

    @Test void surchargeOnlyAboveFiftyLakh() {
        assertEquals(0, BigDecimal.ZERO.compareTo(tax("5000000").surcharge()));
        assertEquals(true, tax("5000001").surcharge().signum() > 0);
    }

    @Test void cessIsFourPercentOfTaxPlusSurcharge() {
        Tax t = tax("6000000");
        assertEquals(0, t.grossTax().add(t.surcharge()).multiply(d("0.04")).compareTo(t.cess()));
    }

    // ---- Taxable flag on salary components (old regime only)

    private static PayslipLineItem line(UUID component, String type, String amount) {
        return PayslipLineItem.builder().componentId(component).componentName("c").componentType(type).amount(d(amount)).build();
    }

    @Test void earningsOfANonTaxableComponentAreExempt_othersStayTaxable() {
        UUID allowance = UUID.randomUUID(), basic = UUID.randomUUID();
        List<PayslipLineItem> lines = List.of(line(allowance, SalaryComponentType.EARNING, "2000"), line(basic, SalaryComponentType.EARNING, "30000"));
        assertEquals(0, d("2000").compareTo(IncomeTaxService.exemptEarnings(lines, Set.of(allowance))));
    }

    @Test void deductionLinesOfAComponentAreNeverCountedAsExemptEarnings() {
        UUID id = UUID.randomUUID();
        assertEquals(0, BigDecimal.ZERO.compareTo(IncomeTaxService.exemptEarnings(List.of(line(id, SalaryComponentType.DEDUCTION, "500")), Set.of(id))));
    }

    @Test void adHocEarningOfANonTaxableComponentIsExempt_butOneWithNoCatalogComponentIsNot() {
        UUID id = UUID.randomUUID();
        List<PayslipLineItem> lines = List.of(line(id, SalaryComponentType.AD_HOC_EARNING, "700"), line(null, SalaryComponentType.AD_HOC_EARNING, "900"));
        assertEquals(0, d("700").compareTo(IncomeTaxService.exemptEarnings(lines, Set.of(id))));
    }

    @Test void noNonTaxableComponents_meansNothingIsExempt() {
        assertEquals(0, BigDecimal.ZERO.compareTo(IncomeTaxService.exemptEarnings(List.of(line(UUID.randomUUID(), SalaryComponentType.EARNING, "100")), Set.of())));
    }

    @Test void newRegimeExemptsOnlyComponentsAlsoMarkedExemptUnderTheNewRegime() {
        SalaryComponentRepository repo = mock(SalaryComponentRepository.class);
        UUID both = UUID.randomUUID(), oldOnly = UUID.randomUUID();
        when(repo.findAll()).thenReturn(List.of(
                SalaryComponent.builder().id(both).name("Transport").type(SalaryComponentType.EARNING).taxable(false).exemptNewRegime(true).build(),
                SalaryComponent.builder().id(oldOnly).name("Meal").type(SalaryComponentType.EARNING).taxable(false).build(),
                SalaryComponent.builder().id(UUID.randomUUID()).name("Basic").type(SalaryComponentType.EARNING).taxable(true).build()));
        IncomeTaxService svc = new IncomeTaxService(null, null, null, null, null, null, null, repo);

        assertEquals(Set.of(both, oldOnly), svc.nonTaxableComponents("OLD"));
        assertEquals(Set.of(both), svc.nonTaxableComponents("NEW"));
    }

    // ---- TX-02: payments outside the annual salary

    private static SalaryComponent comp(UUID id, String type, boolean taxable, boolean outside, boolean includeInTax) {
        return SalaryComponent.builder().id(id).name("c").type(type).taxable(taxable).paidOutsideAnnual(outside).includeInTax(includeInTax).build();
    }

    @Test void outsideAnnualPaymentsAreListedAndCountedOnlyWhenTheComponentIsIncluded() {
        UUID bonus = UUID.randomUUID(), gift = UUID.randomUUID();
        java.util.Map<UUID, SalaryComponent> catalog = java.util.Map.of(
                bonus, comp(bonus, SalaryComponentType.AD_HOC_EARNING, true, true, true),
                gift, comp(gift, SalaryComponentType.AD_HOC_EARNING, true, true, false));
        IncomeTaxService.LineSplit s = IncomeTaxService.split(List.of(
                line(bonus, SalaryComponentType.AD_HOC_EARNING, "5000"), line(gift, SalaryComponentType.AD_HOC_EARNING, "1000"),
                line(UUID.randomUUID(), SalaryComponentType.EARNING, "30000")), catalog, "OLD", "2026-04", "April 2026");
        assertEquals(0, d("6000").compareTo(s.outsideTotal()));
        assertEquals(2, s.outside().size());
        assertEquals(true, s.outside().get(0).included());
        assertEquals(false, s.outside().get(1).included());
        assertEquals(0, BigDecimal.ZERO.compareTo(s.exempt()));
    }

    @Test void freeTextAdHocPaymentWithNoComponentStaysTaxable() {
        IncomeTaxService.LineSplit s = IncomeTaxService.split(List.of(line(null, SalaryComponentType.AD_HOC_EARNING, "900")), java.util.Map.of(), "OLD", "2026-04", "April 2026");
        assertEquals(true, s.outside().get(0).included());
    }

    @Test void anOutsideAnnualEarningComponentFlaggedOnAnEarningTypeIsAlsoSplitOut() {
        UUID id = UUID.randomUUID();
        IncomeTaxService.LineSplit s = IncomeTaxService.split(List.of(line(id, SalaryComponentType.EARNING, "2500")),
                java.util.Map.of(id, comp(id, SalaryComponentType.EARNING, true, true, true)), "NEW", "2026-04", "April 2026");
        assertEquals(1, s.outside().size());
        assertEquals(0, d("2500").compareTo(s.outsideTotal()));
    }

    @Test void anExemptOutsideAnnualPaymentIsNotIncluded_andNotAlsoCountedAsExemptSalary() {
        UUID id = UUID.randomUUID();
        IncomeTaxService.LineSplit s = IncomeTaxService.split(List.of(line(id, SalaryComponentType.AD_HOC_EARNING, "800")),
                java.util.Map.of(id, comp(id, SalaryComponentType.AD_HOC_EARNING, false, true, true)), "OLD", "2026-04", "April 2026");
        assertEquals(false, s.outside().get(0).included());
        assertEquals(0, BigDecimal.ZERO.compareTo(s.exempt()));
    }

    @Test void exemptReimbursementsAreLeftOutOfTaxableIncome() {
        UUID id = UUID.randomUUID();
        IncomeTaxService.LineSplit s = IncomeTaxService.split(List.of(line(id, SalaryComponentType.REIMBURSEMENT, "1200")),
                java.util.Map.of(id, comp(id, SalaryComponentType.REIMBURSEMENT, false, false, true)), "OLD", "2026-04", "April 2026");
        assertEquals(0, d("1200").compareTo(s.exempt()));
    }
}
