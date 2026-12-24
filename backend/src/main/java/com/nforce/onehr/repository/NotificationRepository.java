package com.nforce.onehr.repository;

import com.nforce.onehr.entity.Notification;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;

import java.util.UUID;

@Repository
public interface NotificationRepository extends JpaRepository<Notification, Long>, JpaSpecificationExecutor<Notification> {

    Page<Notification> findByUserIdOrderByCreatedAtDesc(UUID userId, Pageable pageable);

    // Backs the notification bell — the bell must show unread only, never the full history.
    Page<Notification> findByUserIdAndReadFalseOrderByCreatedAtDesc(UUID userId, Pageable pageable);

    long countByUserIdAndReadFalse(UUID userId);

    @Modifying
    @Query("UPDATE Notification n SET n.read = true WHERE n.userId = :userId AND n.read = false")
    void markAllReadByUserId(UUID userId);

    boolean existsByUserIdAndTypeAndCreatedAtAfter(UUID userId, String type, java.time.Instant after);

    /** Which of these links have already been sent as a notification of this type. */
    @Query("SELECT n.linkPath FROM Notification n WHERE n.type = :type AND n.linkPath IN :links")
    java.util.Set<String> findSentLinks(@org.springframework.data.repository.query.Param("type") String type,
                                        @org.springframework.data.repository.query.Param("links") java.util.Collection<String> links);
}
