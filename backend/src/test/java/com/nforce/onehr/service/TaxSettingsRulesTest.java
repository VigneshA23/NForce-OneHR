package com.nforce.onehr.service;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.*;

/** TX-03: the cut-off, approval and reminder rules (pure logic). */
class TaxSettingsRulesTest {

    private static final LocalDate TODAY = LocalDate.of(2027, 2, 10);
    private static TaxDeclarationService.WindowView window(LocalDate opens, LocalDate closes) {
        return new TaxDeclarationService.WindowView("DECLARATION", !TODAY.isBefore(opens) && !TODAY.isAfter(closes), opens, closes, false);
    }
    private static TaxSettingsService.Settings s(boolean allowLate, boolean lateApproval, boolean changeApproval) {
        return new TaxSettingsService.Settings(22, 30, null, changeApproval, allowLate, lateApproval, false, true, true, 30, null, true);
    }

    @Test void insideTheWindowIsOnTime() {
        var a = TaxDeclarationService.accessFor(TODAY, s(false, true, false), window(LocalDate.of(2026, 4, 1), LocalDate.of(2027, 3, 31)), null);
        assertTrue(a.allowed()); assertFalse(a.late());
    }

    @Test void afterTheCutoffExistingEmployeesAreBlockedUnlessLateIsAllowed() {
        var w = window(LocalDate.of(2026, 4, 1), LocalDate.of(2027, 1, 31));
        assertFalse(TaxDeclarationService.accessFor(TODAY, s(false, true, false), w, LocalDate.of(2020, 1, 1)).allowed());
        var late = TaxDeclarationService.accessFor(TODAY, s(true, true, false), w, LocalDate.of(2020, 1, 1));
        assertTrue(late.allowed()); assertTrue(late.late());
    }

    @Test void aNewJoinerCanDeclareAfterTheCutoffWithinTheirDays() {
        var w = window(LocalDate.of(2026, 4, 1), LocalDate.of(2027, 1, 31));
        var a = TaxDeclarationService.accessFor(TODAY, s(false, true, false), w, TODAY.minusDays(10));
        assertTrue(a.allowed()); assertFalse(a.late());
        assertFalse(TaxDeclarationService.accessFor(TODAY, s(false, true, false), w, TODAY.minusDays(40)).allowed());
    }

    @Test void theNewJoinerFinalCutoffStopsNewJoinerDeclarations() {
        assertTrue(TaxDeclarationService.isNewJoiner(TODAY, TODAY.minusDays(5), 30, null));
        assertTrue(TaxDeclarationService.isNewJoiner(TODAY, TODAY.minusDays(5), 30, TODAY));
        assertFalse(TaxDeclarationService.isNewJoiner(TODAY, TODAY.minusDays(5), 30, TODAY.minusDays(1)));
        assertFalse(TaxDeclarationService.isNewJoiner(TODAY, null, 30, null));
        assertFalse(TaxDeclarationService.isNewJoiner(TODAY, TODAY.plusDays(2), 30, null)); // not joined yet
    }

    @Test void afterTheMonthlyCutoffDayItCountsFromNextMonth() {
        assertEquals(LocalDate.of(2027, 2, 1), TaxDeclarationService.countsFrom(LocalDate.of(2027, 2, 22), 22));
        assertEquals(LocalDate.of(2027, 3, 1), TaxDeclarationService.countsFrom(LocalDate.of(2027, 2, 23), 22));
        assertEquals(LocalDate.of(2028, 1, 1), TaxDeclarationService.countsFrom(LocalDate.of(2027, 12, 28), 15));
    }

    @Test void changesToOnTimeDeclarationsNeedApprovalOnlyWhenTheSettingIsOn() {
        var onTime = new TaxDeclarationService.Row("APPROVED", false);
        assertFalse(TaxDeclarationService.changeNeedsApproval(s(false, true, false), onTime, new TaxDeclarationService.Access(true, false)));
        assertTrue(TaxDeclarationService.changeNeedsApproval(s(false, true, true), onTime, new TaxDeclarationService.Access(true, false)));
    }

    @Test void lateDeclarationsFollowTheLateApprovalSetting() {
        var late = new TaxDeclarationService.Row("APPROVED", true);
        assertTrue(TaxDeclarationService.changeNeedsApproval(s(true, true, false), late, new TaxDeclarationService.Access(true, true)));
        assertFalse(TaxDeclarationService.changeNeedsApproval(s(true, false, true), late, new TaxDeclarationService.Access(true, true)));
    }

    @Test void proofCutoffLessThan30DaysAfterTheDeclarationCutoffWarns() {
        assertEquals(1, TaxSettingsService.proofCutoffWarning(LocalDate.of(2027, 1, 31), LocalDate.of(2027, 2, 20)).size());
        assertTrue(TaxSettingsService.proofCutoffWarning(LocalDate.of(2027, 1, 31), LocalDate.of(2027, 3, 2)).isEmpty());
        assertTrue(TaxSettingsService.proofCutoffWarning(null, LocalDate.of(2027, 2, 20)).isEmpty());
    }

    @Test void reminderIsSentSevenAndOneDaysBeforeTheFyCutoffAndTwoDaysBeforeTheMonthlyOne() {
        LocalDate cutoff = LocalDate.of(2027, 1, 31);
        assertNotNull(TaxReminderScheduler.cutoffReminder(LocalDate.of(2027, 1, 24), cutoff, 22));
        assertNotNull(TaxReminderScheduler.cutoffReminder(LocalDate.of(2027, 1, 30), cutoff, 22));
        assertNull(TaxReminderScheduler.cutoffReminder(LocalDate.of(2027, 1, 26), cutoff, 22));
        assertNotNull(TaxReminderScheduler.cutoffReminder(LocalDate.of(2027, 2, 20), cutoff, 22));
        assertNull(TaxReminderScheduler.cutoffReminder(LocalDate.of(2027, 2, 5), cutoff, 22));
    }
}
