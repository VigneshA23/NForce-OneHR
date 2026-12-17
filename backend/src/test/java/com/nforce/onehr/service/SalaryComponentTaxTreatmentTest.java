package com.nforce.onehr.service;

import com.nforce.onehr.entity.SalaryComponent;
import com.nforce.onehr.entity.SalaryComponentType;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SalaryComponentTaxTreatmentTest {

    private static SalaryComponent c(String type) {
        return SalaryComponent.builder().name("x").type(type).build();
    }

    @Test void newRegimeExemptionNeedsATaxExemptedComponent() {
        SalaryComponent s = c(SalaryComponentType.EARNING);
        s.setExemptNewRegime(true);
        assertThrows(IllegalArgumentException.class, () -> SalaryComponentService.normalizeTaxTreatment(s, false));
        s.setTaxable(false);
        assertDoesNotThrow(() -> SalaryComponentService.normalizeTaxTreatment(s, false));
    }

    @Test void newRegimeExemptionRejectedForOtherTypes() {
        for (String type : new String[]{SalaryComponentType.AD_HOC_EARNING, SalaryComponentType.AD_HOC_DEDUCTION, SalaryComponentType.CONTRIBUTION}) {
            SalaryComponent s = c(type);
            s.setTaxable(false);
            s.setExemptNewRegime(true);
            assertThrows(IllegalArgumentException.class, () -> SalaryComponentService.normalizeTaxTreatment(s, false), type);
        }
    }

    @Test void newRegimeExemptionAllowedForAllowanceReimbursementDeduction() {
        for (String type : new String[]{SalaryComponentType.EARNING, SalaryComponentType.REIMBURSEMENT, SalaryComponentType.DEDUCTION}) {
            SalaryComponent s = c(type);
            s.setTaxable(false);
            s.setExemptNewRegime(true);
            assertDoesNotThrow(() -> SalaryComponentService.normalizeTaxTreatment(s, false), type);
        }
    }

    @Test void adHocEarningIsAlwaysPaidOutsideTheAnnualSalary() {
        SalaryComponent s = c(SalaryComponentType.AD_HOC_EARNING);
        SalaryComponentService.normalizeTaxTreatment(s, true);
        assertTrue(s.isPaidOutsideAnnual());
    }

    @Test void paidOutsideAnnualRejectedForDeductions() {
        SalaryComponent s = c(SalaryComponentType.DEDUCTION);
        s.setPaidOutsideAnnual(true);
        assertThrows(IllegalArgumentException.class, () -> SalaryComponentService.normalizeTaxTreatment(s, false));
    }

    @Test void includeInTaxResetsToTrueWhenNotPaidOutsideAnnual() {
        SalaryComponent s = c(SalaryComponentType.EARNING);
        s.setIncludeInTax(false);
        SalaryComponentService.normalizeTaxTreatment(s, false);
        assertTrue(s.isIncludeInTax());
    }

    @Test void includeInTaxIsKeptForOutsideAnnualComponents() {
        SalaryComponent s = c(SalaryComponentType.REIMBURSEMENT);
        s.setPaidOutsideAnnual(true);
        s.setIncludeInTax(false);
        SalaryComponentService.normalizeTaxTreatment(s, false);
        assertFalse(s.isIncludeInTax());
    }
}
