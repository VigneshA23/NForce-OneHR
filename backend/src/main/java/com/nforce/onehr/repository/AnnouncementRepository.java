package com.nforce.onehr.repository;

import com.nforce.onehr.entity.Announcement;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;

@Repository
public interface AnnouncementRepository extends JpaRepository<Announcement, Long> {

    @Query("SELECT a FROM Announcement a WHERE a.publishedAt IS NOT NULL AND a.publishedAt <= :now AND a.active = true ORDER BY a.publishedAt DESC")
    List<Announcement> findPublished(Instant now);

    List<Announcement> findAllByOrderByCreatedAtDesc();

    /** Scheduled announcements whose time has come, oldest first; {@code since} leaves out long-abandoned drafts. */
    @Query("SELECT a.id FROM Announcement a WHERE a.publishedAt IS NULL AND a.active = true "
         + "AND a.scheduledFor <= :now AND a.scheduledFor >= :since ORDER BY a.scheduledFor")
    List<Long> findDueScheduled(@Param("now") Instant now, @Param("since") Instant since);

    /** Publishes it only if nobody has yet: 1 for the one caller that did, so its audience is notified exactly once. */
    @Modifying(flushAutomatically = true)
    @Query("UPDATE Announcement a SET a.publishedAt = :now WHERE a.id = :id AND a.publishedAt IS NULL")
    int claimPublish(@Param("id") Long id, @Param("now") Instant now);
}
