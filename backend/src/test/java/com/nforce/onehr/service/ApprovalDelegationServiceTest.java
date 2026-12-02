package com.nforce.onehr.service;

import com.nforce.onehr.config.AttendanceProperties;
import com.nforce.onehr.dto.ApprovalDelegationDtos.CreateDelegationRequest;
import com.nforce.onehr.dto.ApprovalDelegationDtos.DelegationDto;
import com.nforce.onehr.dto.ApprovalDelegationDtos.MyDelegations;
import com.nforce.onehr.entity.ApprovalDelegation;
import com.nforce.onehr.entity.User;
import com.nforce.onehr.repository.ApprovalDelegationRepository;
import com.nforce.onehr.repository.EmployeeRepository;
import com.nforce.onehr.repository.UserRepository;
import com.nforce.onehr.security.EffectivePermissionService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.security.access.AccessDeniedException;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** LV-12: approvers handing their leave approvals to someone else for a date range. */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ApprovalDelegationServiceTest {

    private static final String ZONE = "Asia/Kolkata";

    @Mock ApprovalDelegationRepository repository;
    @Mock UserRepository userRepository;
    @Mock EmployeeRepository employeeRepository;
    @Mock EffectivePermissionService effectivePermissionService;
    @Mock AuditService auditService;
    @Mock AuditSnapshotSerializer auditSnapshot;
    @Mock NotificationService notificationService;
    @Mock AttendanceProperties attendanceProperties;
    @InjectMocks ApprovalDelegationService service;

    final User manager = User.builder().id(UUID.randomUUID()).email("mgr@x.com").active(true).build();
    final User peer = User.builder().id(UUID.randomUUID()).email("peer@x.com").active(true).build();
    final User employee = User.builder().id(UUID.randomUUID()).email("emp@x.com").active(true).build();
    LocalDate today;

    @BeforeEach
    void setUp() {
        when(attendanceProperties.getZone()).thenReturn(ZONE);
        today = LocalDate.now(ZoneId.of(ZONE));
        for (User u : List.of(manager, peer, employee)) {
            when(userRepository.findByEmail(u.getEmail())).thenReturn(Optional.of(u));
            when(userRepository.findById(u.getId())).thenReturn(Optional.of(u));
        }
        when(effectivePermissionService.hasAuthority(manager, "leave:APPROVE:TEAM")).thenReturn(true);
        when(effectivePermissionService.hasAuthority(peer, "leave:APPROVE:TEAM")).thenReturn(true);
        when(effectivePermissionService.hasAuthority(employee, "leave:APPROVE:TEAM")).thenReturn(false);
        when(repository.save(any())).thenAnswer(i -> {
            ApprovalDelegation d = i.getArgument(0);
            if (d.getId() == null) d.setId(UUID.randomUUID());
            if (d.getCreatedAt() == null) d.setCreatedAt(Instant.now());
            return d;
        });
    }

    private CreateDelegationRequest to(User delegate, LocalDate start, LocalDate end) {
        return new CreateDelegationRequest(delegate.getId(), start, end, "On leave");
    }

    @Test
    void anApprover_handsTheirApprovalsToAPeer_whoIsTold() {
        DelegationDto d = service.create(to(peer, today, today.plusDays(4)), "mgr@x.com");

        assertEquals("ACTIVE", d.status());
        assertEquals(peer.getId(), d.delegateUserId());
        verify(auditService).log(eq(manager.getId()), eq("APPROVAL_DELEGATION_CREATED"), eq(d.id()), isNull(), any());
        verify(notificationService).send(eq(peer.getId()), eq("LEAVE_APPROVAL_DELEGATED"), any(), contains("handed you their leave approvals"), any());
    }

    @Test
    void aDelegationStartingLater_isUpcoming() {
        assertEquals("UPCOMING", service.create(to(peer, today.plusDays(3), today.plusDays(5)), "mgr@x.com").status());
    }

    @Test
    void theDelegate_mustBeSomeoneElseWhoCanApproveLeave() {
        IllegalArgumentException self = assertThrows(IllegalArgumentException.class,
                () -> service.create(to(manager, today, today), "mgr@x.com"));
        assertTrue(self.getMessage().contains("other than yourself"));
        IllegalArgumentException notApprover = assertThrows(IllegalArgumentException.class,
                () -> service.create(to(employee, today, today), "mgr@x.com"));
        assertTrue(notApprover.getMessage().contains("can't approve leave"));
        verify(repository, never()).save(any());
    }

    @Test
    void theDates_mustBeValid_notInThePast_andAtMost180Days() {
        assertThrows(IllegalArgumentException.class, () -> service.create(to(peer, today.plusDays(2), today), "mgr@x.com"));
        assertThrows(IllegalArgumentException.class, () -> service.create(to(peer, today.minusDays(1), today), "mgr@x.com"));
        assertThrows(IllegalArgumentException.class, () -> service.create(to(peer, today, today.plusDays(180)), "mgr@x.com"));
        assertDoesNotThrow(() -> service.create(to(peer, today, today.plusDays(179)), "mgr@x.com"));
    }

    @Test
    void anApprover_hasOneDelegateAtATime() {
        when(repository.findOverlapping(eq(manager.getId()), any(), any(), any())).thenReturn(List.of(ApprovalDelegation.builder()
                .delegatorUserId(manager.getId()).delegateUserId(peer.getId()).startDate(today).endDate(today.plusDays(2)).build()));

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> service.create(to(peer, today.plusDays(1), today.plusDays(3)), "mgr@x.com"));
        assertTrue(e.getMessage().contains("Revoke that first"));
    }

    @Test
    void onlyTheDelegator_canRevoke_andRevokingEndsItAtOnce() {
        ApprovalDelegation d = ApprovalDelegation.builder().id(UUID.randomUUID()).delegatorUserId(manager.getId())
                .delegateUserId(peer.getId()).startDate(today).endDate(today.plusDays(2)).build();
        when(repository.findById(d.getId())).thenReturn(Optional.of(d));

        assertThrows(AccessDeniedException.class, () -> service.revoke(d.getId(), "peer@x.com"));
        service.revoke(d.getId(), "mgr@x.com");

        assertNotNull(d.getRevokedAt());
        assertFalse(d.coversDate(today));
        verify(auditService).log(eq(manager.getId()), eq("APPROVAL_DELEGATION_REVOKED"), eq(d.getId()), any(), any());
        assertThrows(IllegalStateException.class, () -> service.revoke(d.getId(), "mgr@x.com"));
    }

    @Test
    void lookups_followOnlyLiveDelegationsCoveringTheDate() {
        ApprovalDelegation d = ApprovalDelegation.builder().delegatorUserId(manager.getId()).delegateUserId(peer.getId())
                .startDate(today).endDate(today).build();
        when(repository.findActiveFrom(any(), eq("LEAVE"), eq(today))).thenReturn(List.of(d));
        when(repository.findActiveTo(peer.getId(), "LEAVE", today)).thenReturn(List.of(d));

        assertTrue(service.isDelegate(manager.getId(), peer.getId(), today));
        assertFalse(service.isDelegate(manager.getId(), employee.getId(), today));
        assertFalse(service.isDelegate(manager.getId(), manager.getId(), today));
        assertEquals(peer.getId(), service.activeDelegates(List.of(manager.getId()), today).get(manager.getId()));
        assertEquals(Set.of(manager.getId()), service.delegatorsFor(peer.getId(), today));
    }

    @Test
    void mine_splitsGivenAndReceived_andOffersOtherApproversAsCandidates() {
        ApprovalDelegation given = ApprovalDelegation.builder().id(UUID.randomUUID()).delegatorUserId(manager.getId())
                .delegateUserId(peer.getId()).startDate(today).endDate(today.plusDays(1)).build();
        when(repository.findCurrentFor(manager.getId(), "LEAVE", today)).thenReturn(List.of(given));
        when(effectivePermissionService.activeUserIdsWithAuthority("leave", "APPROVE", "TEAM"))
                .thenReturn(Set.of(manager.getId(), peer.getId()));
        when(userRepository.findAllById(any())).thenReturn(List.of(peer));

        MyDelegations mine = service.mine("mgr@x.com");

        assertEquals(1, mine.given().size());
        assertTrue(mine.received().isEmpty());
        assertEquals(List.of(peer.getId()), mine.candidates().stream().map(c -> c.userId()).toList());
    }
}
