package com.nforce.onehr.service;

import com.nforce.onehr.config.AttendanceProperties;
import com.nforce.onehr.entity.LeaveSettings;
import com.nforce.onehr.repository.LeaveBalanceRepository;
import com.nforce.onehr.repository.LeaveSettingsRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** YE-06: the leave-year start month setting and its lock. */
@ExtendWith(MockitoExtension.class)
class LeaveYearSettingsServiceTest {

    @Mock private LeaveSettingsRepository settingsRepo;
    @Mock private LeaveBalanceRepository balanceRepo;
    @Mock private AuditService audit;

    private LeaveYearSettingsService service;
    private final UUID actor = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        service = new LeaveYearSettingsService(settingsRepo, balanceRepo, audit, new AttendanceProperties()) {
            @Override
            LocalDate today() {
                return LocalDate.of(2026, 12, 3);
            }
        };
    }

    @AfterEach
    void resetToJanuary() {
        LeaveYear.setStartMonth(1);
    }

    private static LeaveSettings row(int month) {
        return LeaveSettings.builder().id((short) 1).leaveYearStartMonth(month).build();
    }

    @Test
    void theDefault_isJanuary_andTheCurrentYearIsTheCalendarYear() {
        when(settingsRepo.findById((short) 1)).thenReturn(Optional.of(row(1)));
        service.refresh();
        LeaveYearSettingsService.LeaveYearView view = service.view();
        assertEquals(1, view.startMonth());
        assertEquals("January", view.startMonthName());
        assertEquals(2026, view.current().year());
        assertEquals("2026", view.current().label());
        assertEquals(2, view.viewable().size()); // 3 Dec: 2027 can be planned too
    }

    @Test
    void refresh_picksUpTheStoredMonth() {
        when(settingsRepo.findById((short) 1)).thenReturn(Optional.of(row(4)));
        service.refresh();
        assertEquals(4, LeaveYear.startMonth());
        LeaveYearSettingsService.LeaveYearView view = service.view();
        assertEquals("FY 2026-27", view.current().label());
        assertEquals(LocalDate.of(2026, 4, 1), view.current().start());
        assertEquals(LocalDate.of(2027, 3, 31), view.current().end());
        assertEquals(1, view.viewable().size()); // December is not in the last two months of an April year
    }

    @Test
    void withNoBalancesForTheCurrentYear_theStartMonthCanBeChanged_andItIsAudited() {
        when(settingsRepo.findById((short) 1)).thenReturn(Optional.of(row(1)));
        when(balanceRepo.existsByYearGreaterThanEqual(anyInt())).thenReturn(false);

        LeaveYearSettingsService.LeaveYearSettings result = service.update(4, actor);

        assertEquals(4, LeaveYear.startMonth());
        assertEquals(4, result.startMonth());
        assertEquals("April", result.startMonthName());
        assertFalse(result.locked());
        verify(balanceRepo, atLeastOnce()).existsByYearGreaterThanEqual(2026);
        verify(settingsRepo).save(argThat(s -> s.getLeaveYearStartMonth() == 4 && actor.equals(s.getUpdatedBy())));
        verify(audit).log(eq(actor), eq(LeaveYearSettingsService.AUDIT_ACTION), isNull(),
                eq("{\"leaveYearStartMonth\":1}"), eq("{\"leaveYearStartMonth\":4}"));
    }

    @Test
    void onceBalancesExistForTheCurrentLeaveYear_changingTheStartMonthIsRefused() {
        when(settingsRepo.findById((short) 1)).thenReturn(Optional.of(row(1)));
        when(balanceRepo.existsByYearGreaterThanEqual(2026)).thenReturn(true);

        IllegalStateException e = assertThrows(IllegalStateException.class, () -> service.update(4, actor));

        assertTrue(e.getMessage().contains("2026"), e.getMessage());
        assertTrue(e.getMessage().contains("guided conversion"), e.getMessage());
        assertEquals(1, LeaveYear.startMonth());
        verify(settingsRepo, never()).save(any());
        verifyNoInteractions(audit);
        LeaveYearSettingsService.LeaveYearSettings s = service.settings();
        assertTrue(s.locked());
        assertNotNull(s.lockReason());
    }

    @Test
    void savingTheSameMonth_isANoOp_evenWhenLocked() {
        when(settingsRepo.findById((short) 1)).thenReturn(Optional.of(row(1)));
        lenient().when(balanceRepo.existsByYearGreaterThanEqual(anyInt())).thenReturn(true);
        service.update(1, actor);
        verify(settingsRepo, never()).save(any());
        verifyNoInteractions(audit);
    }

    @Test
    void anInvalidMonth_isRejected() {
        assertThrows(IllegalArgumentException.class, () -> service.update(13, actor));
        assertThrows(IllegalArgumentException.class, () -> service.update(0, actor));
    }
}
