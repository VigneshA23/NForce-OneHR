package com.nforce.onehr.service;

import com.nforce.onehr.entity.AccountOwner;
import com.nforce.onehr.entity.User;
import com.nforce.onehr.exception.GovernanceBoundaryException;
import com.nforce.onehr.exception.HighRiskConfirmationRequiredException;
import com.nforce.onehr.repository.AccountOwnerRepository;
import com.nforce.onehr.repository.EmployeeRepository;
import com.nforce.onehr.repository.UserRepository;
import com.nforce.onehr.security.GovernanceFenceService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Account Owner rules (V346): owner-only, at most two, never zero, confirmed with a reason, fully recorded. */
@ExtendWith(MockitoExtension.class)
class AccountOwnerServiceTest {

    private static final String REASON = "Second owner for continuity";

    @Mock AccountOwnerRepository ownerRepository;
    @Mock UserRepository userRepository;
    @Mock EmployeeRepository employeeRepository;
    @Mock GovernanceEventRecorder events;
    @Mock NotificationService notificationService;
    @Mock GovernanceFenceService fences;
    @Mock com.nforce.onehr.security.ForceLogoutBroadcaster broadcaster;

    AccountOwnerService service;

    final User owner = user("owner@x.com");
    final User other = user("other@x.com");
    final User third = user("third@x.com");

    @BeforeEach
    void setUp() {
        service = new AccountOwnerService(ownerRepository, userRepository, employeeRepository, events, notificationService, fences, broadcaster);
        for (User u : List.of(owner, other, third)) {
            lenient().when(userRepository.findByEmail(u.getEmail())).thenReturn(Optional.of(u));
            lenient().when(userRepository.findById(u.getId())).thenReturn(Optional.of(u));
        }
        lenient().when(ownerRepository.isActiveOwner(owner.getId())).thenReturn(true);
        lenient().when(ownerRepository.save(any())).thenAnswer(i -> i.getArgument(0));
    }

    private static User user(String email) {
        return User.builder().id(UUID.randomUUID()).email(email).active(true).roles(new HashSet<>()).build();
    }

    private static AccountOwner row(User u, int slot) {
        return AccountOwner.builder().id(UUID.randomUUID()).userId(u.getId()).slot((short) slot).build();
    }

    @Test
    void nominate_addsASecondOwnerInTheFreeSlot_recordsAndNotifies() {
        when(ownerRepository.findActiveForUpdate()).thenReturn(List.of(row(owner, 1)));

        AccountOwnerService.OwnerView view = service.nominate(other.getId(), REASON, true, owner.getEmail());

        ArgumentCaptor<AccountOwner> saved = ArgumentCaptor.forClass(AccountOwner.class);
        verify(ownerRepository).save(saved.capture());
        assertEquals(2, saved.getValue().getSlot());
        assertEquals(owner.getId(), saved.getValue().getNominatedBy());
        assertEquals(other.getId(), view.userId());
        ArgumentCaptor<GovernanceEventRecorder.Change> change = ArgumentCaptor.forClass(GovernanceEventRecorder.Change.class);
        verify(events).applied(change.capture());
        assertEquals("GOVERNANCE_OWNER_ADDED", change.getValue().eventType());
        assertEquals(REASON, change.getValue().reason());
        verify(notificationService).send(eq(other.getId()), eq("GOVERNANCE"), anyString(), anyString(), anyString());
    }

    @Test
    void nominate_aThirdOwner_isRefused() {
        when(ownerRepository.findActiveForUpdate()).thenReturn(List.of(row(owner, 1), row(other, 2)));

        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> service.nominate(third.getId(), REASON, true, owner.getEmail()));
        assertTrue(e.getMessage().contains("at most 2"));
        verify(ownerRepository, never()).save(any());
        verifyNoInteractions(events);
    }

    @Test
    void nominate_byANonOwner_isRefused_evenASuperAdmin() {
        assertThrows(GovernanceBoundaryException.class, () -> service.nominate(third.getId(), REASON, true, other.getEmail()));
        verify(ownerRepository, never()).save(any());
    }

    @Test
    void nominate_withoutConfirmation_needsConfirming_andWritesNothing() {
        assertThrows(HighRiskConfirmationRequiredException.class, () -> service.nominate(other.getId(), REASON, false, owner.getEmail()));
        assertThrows(HighRiskConfirmationRequiredException.class, () -> service.nominate(other.getId(), " ", true, owner.getEmail()));
        verify(ownerRepository, never()).save(any());
    }

    @Test
    void nominate_aShortReason_isRejected() {
        assertThrows(IllegalArgumentException.class, () -> service.nominate(other.getId(), "too short", true, owner.getEmail()));
    }

    @Test
    void nominate_inactiveOrExitedOrSelf_isRefused() {
        assertThrows(IllegalStateException.class, () -> service.nominate(owner.getId(), REASON, true, owner.getEmail()));
        other.setActive(false);
        assertThrows(IllegalArgumentException.class, () -> service.nominate(other.getId(), REASON, true, owner.getEmail()));
        when(employeeRepository.findExitedAt(third.getId())).thenReturn(LocalDateTime.now());
        assertThrows(IllegalArgumentException.class, () -> service.nominate(third.getId(), REASON, true, owner.getEmail()));
        verify(ownerRepository, never()).save(any());
    }

    @Test
    void remove_theLastOwner_isRefused_includingStepDown() {
        when(ownerRepository.findActiveForUpdate()).thenReturn(List.of(row(owner, 1)));
        when(ownerRepository.findActiveWithActiveUser()).thenReturn(List.of(row(owner, 1)));

        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> service.remove(owner.getId(), REASON, true, owner.getEmail()));
        assertTrue(e.getMessage().contains("only Account Owner"));
        verify(ownerRepository, never()).save(any());
    }

    @Test
    void remove_whenTheOtherOwnerIsDeactivated_isRefused_soAnUsableOwnerAlwaysRemains() {
        when(ownerRepository.findActiveForUpdate()).thenReturn(List.of(row(owner, 1), row(other, 2)));
        when(ownerRepository.findActiveWithActiveUser()).thenReturn(List.of(row(other, 2))); // owner's account is inactive

        assertThrows(IllegalStateException.class, () -> service.remove(other.getId(), REASON, true, owner.getEmail()));
    }

    @Test
    void stepDown_isAllowed_whileAnotherOwnerRemains() {
        AccountOwner mine = row(owner, 1);
        when(ownerRepository.findActiveForUpdate()).thenReturn(List.of(mine, row(other, 2)));
        when(ownerRepository.findActiveWithActiveUser()).thenReturn(List.of(mine, row(other, 2)));

        service.remove(owner.getId(), REASON, true, owner.getEmail());

        assertNotNull(mine.getRevokedAt());
        assertEquals(owner.getId(), mine.getRevokedBy());
        verify(events).applied(argThat(c -> c.eventType().equals("GOVERNANCE_OWNER_REMOVED")));
    }

    @Test
    void bootstrap_onlyWhenNoOwnerExists() {
        when(ownerRepository.findActiveForUpdate()).thenReturn(List.of(row(other, 1)));
        assertFalse(service.bootstrap(owner));
        verify(ownerRepository, never()).save(any());

        when(ownerRepository.findActiveForUpdate()).thenReturn(List.of());
        assertTrue(service.bootstrap(owner));
        verify(ownerRepository).save(argThat(o -> o.getUserId().equals(owner.getId()) && o.getSlot() == 1 && o.getNominatedBy() == null));
        verify(events).applied(argThat(c -> c.eventType().equals("GOVERNANCE_OWNER_BOOTSTRAPPED") && c.actorId() == null));
    }
}
