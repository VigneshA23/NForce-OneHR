package com.nforce.onehr.service;

import com.nforce.onehr.dto.NotificationPreferencesDto;
import com.nforce.onehr.entity.Notification;
import com.nforce.onehr.entity.NotificationPreference;
import com.nforce.onehr.repository.NotificationPreferenceRepository;
import com.nforce.onehr.repository.NotificationRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The notification switches in User preferences: what they silence, and what they can never silence. */
@ExtendWith(MockitoExtension.class)
class NotificationPreferenceServiceTest {

    @Mock private NotificationPreferenceRepository repository;
    @Mock private NotificationRepository notificationRepository;

    private NotificationPreferenceService preferences;
    private NotificationService notifications;
    private final UUID everythingOff = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        preferences = new NotificationPreferenceService(repository);
        notifications = new NotificationService(notificationRepository);
        ReflectionTestUtils.setField(notifications, "preferences", preferences);
        NotificationPreference off = NotificationPreference.builder().userId(everythingOff).emailCopies(false)
                .hrAnnouncements(false).leaveUpdates(false).approvalUpdates(false).documentReminders(false).build();
        lenient().when(repository.findOptOuts()).thenReturn(List.of(new NotificationPreferenceRepository.OptOut() {
            @Override public NotificationPreference getPreference() { return off; }
            @Override public String getEmail() { return "Asha@Example.com"; }
        }));
    }

    @Test
    void aSwitchedOffKindIsNotCreated_forThatPersonOnly() {
        for (String type : List.of("ANNOUNCEMENT", "LEAVE_APPROVED", "LEAVE_REJECTED", "DOCUMENT_REMINDER")) {
            notifications.send(everythingOff, type, "t", "m", "/x");
        }
        verify(notificationRepository, never()).save(any());

        UUID other = UUID.randomUUID();
        notifications.send(other, "LEAVE_APPROVED", "t", "m", "/x");
        verify(notificationRepository).save(argThat((Notification n) -> n.getUserId().equals(other)));
    }

    @Test
    void securityAccountAndActionItemsArriveWithEverySwitchOff() {
        List<String> always = List.of("ACCOUNT", "SECURITY", "GOVERNANCE", "LEAVE_REQUEST_SUBMITTED",
                "LEAVE_CANCELLATION_REQUESTED", "LEAVE_APPROVAL_ESCALATED", "ATTENDANCE", "OVERTIME_SUBMITTED",
                "REGULARIZATION_SUBMITTED", "ATTENDANCE_PENALTY_DISPUTE_RAISED", "POLICY_PUBLISHED", "POLICY_REMINDER",
                "DOCUMENT_REJECTED", "DOCUMENT_EXPIRY", "LEAVE_CANCELLATION_REJECTED", "EXIT_ANYTHING", "SOMETHING_NEW");
        for (String type : always) notifications.send(everythingOff, type, "t", "m", "/x");
        verify(notificationRepository, times(always.size())).save(any());
    }

    @Test
    void aWithdrawnRequestIsMutedForTheApprover_neverForTheRequester() {
        assertThat(preferences.allowsInApp(everythingOff, "ATTENDANCE_REQUEST_CANCELLED", "/approvals?type=WFH")).isFalse();
        assertThat(preferences.allowsInApp(everythingOff, "ATTENDANCE_REQUEST_CANCELLED", "/attendance")).isTrue();
        assertThat(preferences.allowsInApp(everythingOff, "ATTENDANCE_REQUEST_CANCELLED", null)).isTrue();
    }

    @Test
    void aBulkSendReadsTheSwitchesOnce() {
        for (int i = 0; i < 200; i++) notifications.send(UUID.randomUUID(), "ANNOUNCEMENT", "t", "m", "/x");
        verify(repository, times(1)).findOptOuts();
        verify(repository, never()).findById(any());
    }

    @Test
    void aBrokenPreferenceReadNeverLosesANotification() {
        when(repository.findOptOuts()).thenThrow(new IllegalStateException("db down"));
        notifications.send(everythingOff, "LEAVE_APPROVED", "t", "m", "/x");
        verify(notificationRepository).save(any());
    }

    @Test
    void emailCopiesFollowTheEmailSwitch_whateverTheCaseOfTheAddress() {
        assertThat(preferences.allowsEmailCopy("asha@example.com")).isFalse();
        assertThat(preferences.allowsEmailCopy("someone@example.com")).isTrue();
    }

    @Test
    void everythingIsOnUntilSaved_andASaveIsKept() {
        UUID me = UUID.randomUUID();
        when(repository.findById(me)).thenReturn(Optional.empty());
        when(repository.save(any())).thenAnswer(i -> i.getArgument(0));
        assertThat(preferences.get(me)).isEqualTo(new NotificationPreferencesDto(true, true, true, true, true));

        NotificationPreferencesDto wanted = new NotificationPreferencesDto(true, false, true, false, true);
        assertThat(preferences.save(me, wanted)).isEqualTo(wanted);
        verify(repository).save(argThat((NotificationPreference p) -> p.getUserId().equals(me) && !p.isHrAnnouncements() && p.isLeaveUpdates()));
    }
}
