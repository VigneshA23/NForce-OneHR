package com.nforce.onehr.repository;

import com.nforce.onehr.entity.NotificationPreference;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.List;
import java.util.UUID;

public interface NotificationPreferenceRepository extends JpaRepository<NotificationPreference, UUID> {

    interface OptOut {
        NotificationPreference getPreference();
        String getEmail();
    }

    /** Everybody who switched something off, with their email — a handful of rows, read once per snapshot. */
    @Query("SELECT p AS preference, u.email AS email FROM NotificationPreference p, User u WHERE u.id = p.userId "
            + "AND (p.emailCopies = false OR p.hrAnnouncements = false OR p.leaveUpdates = false "
            + "OR p.approvalUpdates = false OR p.documentReminders = false)")
    List<OptOut> findOptOuts();
}
