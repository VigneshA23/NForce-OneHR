package com.nforce.onehr.service;

import com.nforce.onehr.entity.EmployeeCompensation;
import com.nforce.onehr.entity.ExitCase;
import com.nforce.onehr.entity.ExitSettings;
import com.nforce.onehr.entity.ExitSettlementLine;
import com.nforce.onehr.entity.LeaveBalance;
import com.nforce.onehr.entity.SalaryComponent;
import com.nforce.onehr.entity.SalaryComponentType;
import com.nforce.onehr.entity.SalaryStructure;
import com.nforce.onehr.entity.SalaryStructureComponent;
import com.nforce.onehr.repository.EmployeeCompensationRepository;
import com.nforce.onehr.repository.ExitSettingsRepository;
import com.nforce.onehr.repository.ExitSettlementLineRepository;
import com.nforce.onehr.repository.LeaveBalanceRepository;
import com.nforce.onehr.repository.SalaryStructureComponentRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/** US-E06: notice served, shortfall, buyout / recovery, waiver and leave adjustment. */
@ExtendWith(MockitoExtension.class)
class ExitNoticeServiceTest {

    @Mock private ExitSettingsRepository settingsRepository;
    @Mock private ExitSettlementLineRepository lineRepository;
    @Mock private EmployeeCompensationRepository compensationRepository;
    @Mock private SalaryStructureComponentRepository structureComponentRepository;
    @Mock private SalaryStructureResolutionService resolutionService;
    @Mock private LeaveBalanceRepository leaveBalanceRepository;
    @InjectMocks private ExitNoticeService service;

    private final UUID employee = UUID.randomUUID();
    private final UUID elType = UUID.randomUUID();
    private final UUID actor = UUID.randomUUID();
    private ExitSettings settings;
    private LeaveBalance balance;

    private static BigDecimal bd(String v) { return new BigDecimal(v); }

    @BeforeEach
    void setUp() {
        settings = ExitSettings.builder().build();
        lenient().when(settingsRepository.findById(ExitSettings.SINGLETON_ID)).thenReturn(Optional.of(settings));
        lenient().when(lineRepository.findByCaseIdAndLineType(any(), any())).thenReturn(Optional.empty());

        // Annual CTC 1,200,000: Basic 600,000 (monthly 50,000), HRA 300,000, Special 300,000 -> Gross monthly 100,000.
        SalaryComponent basic = SalaryComponent.builder().name("Basic").type(SalaryComponentType.EARNING).build();
        SalaryComponent hra = SalaryComponent.builder().name("HRA").type(SalaryComponentType.EARNING).build();
        SalaryComponent special = SalaryComponent.builder().name("Special").type(SalaryComponentType.EARNING).build();
        SalaryComponent pf = SalaryComponent.builder().name("Employer PF").type(SalaryComponentType.CONTRIBUTION).build();
        SalaryStructureComponent sBasic = SalaryStructureComponent.builder().id(UUID.randomUUID()).component(basic).build();
        SalaryStructureComponent sHra = SalaryStructureComponent.builder().id(UUID.randomUUID()).component(hra).build();
        SalaryStructureComponent sSpecial = SalaryStructureComponent.builder().id(UUID.randomUUID()).component(special).build();
        SalaryStructureComponent sPf = SalaryStructureComponent.builder().id(UUID.randomUUID()).component(pf).build();
        SalaryStructure structure = SalaryStructure.builder().id(UUID.randomUUID()).build();
        EmployeeCompensation comp = EmployeeCompensation.builder().employeeId(employee).structure(structure).ctc(bd("1200000")).build();
        lenient().when(compensationRepository.findByEmployeeIdAndEffectiveAt(any(), any())).thenReturn(Optional.of(comp));
        List<SalaryStructureComponent> components = List.of(sBasic, sHra, sSpecial, sPf);
        lenient().when(structureComponentRepository.findByStructureId(structure.getId())).thenReturn(components);
        lenient().when(resolutionService.resolveAnnualValues(components, comp.getCtc())).thenReturn(Map.of(
                sBasic.getId(), bd("600000"), sHra.getId(), bd("300000"), sSpecial.getId(), bd("300000"), sPf.getId(), bd("72000")));

        balance = LeaveBalance.builder().employeeUserId(employee).totalDays(bd("12")).usedDays(bd("4")).build();
        lenient().when(leaveBalanceRepository.findByEmployeeUserIdAndLeaveTypeIdAndYear(employee, elType, 2026)).thenReturn(Optional.of(balance));
    }

    /** Resigned on 1 Jun 2026 with a 60-day policy notice. */
    private ExitCase theCase() {
        return ExitCase.builder().id(UUID.randomUUID()).employeeUserId(employee).noticeDays(60)
                .resignationDate(LocalDate.of(2026, 6, 1)).build();
    }

    private void allowLeaveAdjustment() {
        settings.setAllowLeaveAdjustment(true);
        settings.setLeaveAdjustTypeId(elType);
    }

    @Test
    void servedCountsBothEndsAndShortfallNeverGoesNegative() {
        assertEquals(60, ExitNoticeService.served(LocalDate.of(2026, 6, 1), LocalDate.of(2026, 7, 30)));
        assertEquals(1, ExitNoticeService.served(LocalDate.of(2026, 6, 1), LocalDate.of(2026, 6, 1)));
        assertEquals(0, ExitNoticeService.shortfall(60, 75));
        assertEquals(10, ExitNoticeService.shortfall(60, 50));
    }

    @Test
    void fullNoticeHasNoShortfallAndNoRecoveryLine() {
        ExitCase c = theCase();
        ExitNoticeService.Calc k = service.apply(c, LocalDate.of(2026, 7, 30), false, null, true, actor); // served 60
        assertEquals(0, k.shortfall());
        assertEquals(0, k.recovery().signum());
        assertFalse(k.payMissing());
        assertEquals(60, c.getNoticeServedDays());
        verify(lineRepository, never()).save(any());
    }

    @Test
    void shortfallIsPerDayBasicTimesDaysUsingTheLwdMonth() {
        ExitCase c = theCase();
        // LWD 20 Jun 2026: served 20, shortfall 40. Basic 50,000 / 30 days (June) x 40 = 66,666.67.
        ExitNoticeService.Calc k = service.apply(c, LocalDate.of(2026, 6, 20), false, null, true, actor);
        assertEquals(40, k.shortfall());
        assertEquals(BASIC_PER_DAY_JUNE, k.perDayPay());
        assertEquals(bd("66666.67"), k.recovery());
        assertEquals(bd("66666.67"), c.getRecoveryAmount());
        assertEquals("BASIC", c.getBuyoutBasis());

        ArgumentCaptor<ExitSettlementLine> line = ArgumentCaptor.forClass(ExitSettlementLine.class);
        verify(lineRepository).save(line.capture());
        assertEquals(ExitSettlementLine.NOTICE_RECOVERY, line.getValue().getLineType());
        assertEquals(ExitSettlementLine.DEDUCTION, line.getValue().getDirection());
        assertEquals(bd("66666.67"), line.getValue().getAmount());
    }

    private static final BigDecimal BASIC_PER_DAY_JUNE = bd("1666.67");

    @Test
    void grossBasisUsesTheSumOfEarningsAndIgnoresEmployerContributions() {
        settings.setBuyoutBasis("GROSS");
        ExitCase c = theCase();
        // Gross 100,000 / 30 x 40 = 133,333.33.
        ExitNoticeService.Calc k = service.apply(c, LocalDate.of(2026, 6, 20), false, null, true, actor);
        assertEquals("GROSS", k.basis());
        assertEquals(bd("133333.33"), k.recovery());
    }

    @Test
    void waiverZeroesTheRecoveryAndRecordsReasonAndApprover() {
        ExitCase c = theCase();
        ExitNoticeService.Calc k = service.apply(c, LocalDate.of(2026, 6, 20), true, "Critical project handover done", true, actor);
        assertEquals(0, k.recovery().signum());
        assertTrue(c.isShortfallWaived());
        assertEquals("Critical project handover done", c.getWaiverReason());
        assertEquals(actor, c.getWaivedBy());
        assertTrue(c.getWaivedAt() != null);
        assertEquals(40, c.getShortfallDays());
        verify(lineRepository, never()).save(any());
    }

    @Test
    void waiverNeedsAReasonWhenThereIsAShortfall() {
        ExitCase c = theCase();
        assertThrows(IllegalArgumentException.class, () -> service.apply(c, LocalDate.of(2026, 6, 20), true, "  ", true, actor));
        // no shortfall, nothing to waive: no reason needed and no waiver is recorded
        service.apply(c, LocalDate.of(2026, 7, 30), true, null, true, actor);
        assertFalse(c.isShortfallWaived());
    }

    @Test
    void waivingARecoveryThatWasAlreadyRaisedRemovesTheLine() {
        ExitCase c = theCase();
        ExitSettlementLine existing = ExitSettlementLine.builder().caseId(c.getId()).lineType(ExitSettlementLine.NOTICE_RECOVERY).amount(bd("1")).build();
        lenient().when(lineRepository.findByCaseIdAndLineType(c.getId(), ExitSettlementLine.NOTICE_RECOVERY)).thenReturn(Optional.of(existing));
        service.apply(c, LocalDate.of(2026, 6, 20), true, "Waived by CHRO", true, actor);
        verify(lineRepository).delete(existing);
    }

    @Test
    void availableLeaveReducesTheShortfallFirstAndDropsTheBalance() {
        allowLeaveAdjustment();
        ExitCase c = theCase();
        // 12 - 4 = 8 days available; shortfall 40 -> adjust 8, net 32; recovery 50,000 / 30 x 32 = 53,333.33.
        ExitNoticeService.Calc k = service.apply(c, LocalDate.of(2026, 6, 20), false, null, true, actor);
        assertEquals(bd("8.0"), k.leaveAdjusted());
        assertEquals(bd("32.0"), k.netShortfall());
        assertEquals(bd("53333.33"), k.recovery());
        assertEquals(bd("12.0"), balance.getUsedDays().setScale(1)); // 4 + 8
        assertEquals(elType, c.getLeaveAdjustTypeId());
        verify(leaveBalanceRepository).save(balance);
    }

    @Test
    void leaveCoveringTheWholeShortfallLeavesNothingToRecover() {
        allowLeaveAdjustment();
        balance.setUsedDays(bd("0"));
        ExitCase c = theCase();
        // 12 days available, shortfall 10 (LWD 21 Jul: served 51... pick LWD 19 Jul: served 49, shortfall 11 -> use 30 Jul-1 = served 59)
        ExitNoticeService.Calc k = service.apply(c, LocalDate.of(2026, 7, 20), false, null, true, actor); // served 50, shortfall 10
        assertEquals(bd("10.0"), k.leaveAdjusted());
        assertEquals(0, k.recovery().signum());
        verify(lineRepository, never()).save(any());
    }

    @Test
    void leaveIsUsedInHalfDays() {
        allowLeaveAdjustment();
        balance.setTotalDays(bd("5.7"));
        balance.setUsedDays(bd("0"));
        ExitCase c = theCase();
        ExitNoticeService.Calc k = service.apply(c, LocalDate.of(2026, 6, 20), false, null, true, actor);
        assertEquals(bd("5.5"), k.leaveAdjusted());
        assertEquals(bd("34.5"), k.netShortfall());
    }

    @Test
    void noLeaveAdjustmentWhenThePolicyForbidsIt() {
        ExitCase c = theCase();
        ExitNoticeService.Calc k = service.apply(c, LocalDate.of(2026, 6, 20), false, null, true, actor);
        assertEquals(0, k.leaveAdjusted().signum());
        assertEquals(bd("4.0"), balance.getUsedDays().setScale(1));
        verify(leaveBalanceRepository, never()).save(any());
    }

    @Test
    void hrCanOptOutOfLeaveAdjustment() {
        allowLeaveAdjustment();
        ExitCase c = theCase();
        ExitNoticeService.Calc k = service.apply(c, LocalDate.of(2026, 6, 20), false, null, false, actor);
        assertEquals(0, k.leaveAdjusted().signum());
        assertEquals(bd("66666.67"), k.recovery());
    }

    @Test
    void recalculatingDoesNotTakeTheLeaveTwice() {
        allowLeaveAdjustment();
        ExitCase c = theCase();
        service.apply(c, LocalDate.of(2026, 6, 20), false, null, true, actor);
        service.apply(c, LocalDate.of(2026, 6, 20), false, null, true, actor);
        assertEquals(bd("12.0"), balance.getUsedDays().setScale(1)); // 4 + 8, not 4 + 16
        assertEquals(bd("8.0"), c.getLeaveAdjustedDays());
    }

    @Test
    void waivingAfterLeaveWasTakenGivesTheLeaveBack() {
        allowLeaveAdjustment();
        ExitCase c = theCase();
        service.apply(c, LocalDate.of(2026, 6, 20), false, null, true, actor);
        service.apply(c, LocalDate.of(2026, 6, 20), true, "Waived", true, actor);
        assertEquals(bd("4.0"), balance.getUsedDays().setScale(1));
        assertEquals(0, c.getLeaveAdjustedDays().signum());
    }

    @Test
    void withdrawalReleasesLeaveLineAndTheCalculation() {
        allowLeaveAdjustment();
        ExitCase c = theCase();
        ExitSettlementLine line = ExitSettlementLine.builder().caseId(c.getId()).lineType(ExitSettlementLine.NOTICE_RECOVERY).amount(bd("5")).build();
        service.apply(c, LocalDate.of(2026, 6, 20), false, null, true, actor);
        lenient().when(lineRepository.findByCaseIdAndLineType(c.getId(), ExitSettlementLine.NOTICE_RECOVERY)).thenReturn(Optional.of(line));
        service.release(c);
        assertEquals(bd("4.0"), balance.getUsedDays().setScale(1));
        assertEquals(0, c.getRecoveryAmount().signum());
        assertNull(c.getNoticeServedDays());
        assertNull(c.getNoticeCalculatedAt());
        verify(lineRepository).delete(line);
    }

    @Test
    void missingSalaryStructureIsFlaggedNotGuessed() {
        lenient().when(compensationRepository.findByEmployeeIdAndEffectiveAt(any(), any())).thenReturn(Optional.empty());
        lenient().when(compensationRepository.findByEmployeeIdAndEffectiveToIsNull(any())).thenReturn(Optional.empty());
        ExitCase c = theCase();
        ExitNoticeService.Calc k = service.apply(c, LocalDate.of(2026, 6, 20), false, null, true, actor);
        assertTrue(k.payMissing());
        assertNull(k.perDayPay());
        assertEquals(0, k.recovery().signum());
        assertTrue(c.isPayMissing());
    }
}
