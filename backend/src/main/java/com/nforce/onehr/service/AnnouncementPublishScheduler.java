package com.nforce.onehr.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.List;

/** Every five minutes: publishes the announcements whose scheduled time has come and notifies their audience, once each. */
@Component
@RequiredArgsConstructor
@Slf4j
public class AnnouncementPublishScheduler {

    private final AnnouncementService announcementService;

    @Scheduled(cron = "${app.announcements.publish-cron:0 */5 * * * *}")
    public void run() {
        Instant now = Instant.now();
        List<Long> due;
        try {
            due = announcementService.dueScheduled(now);
        } catch (Exception e) {
            log.error("Scheduled announcement lookup failed", e);
            return;
        }
        for (Long id : due) {
            try {
                if (announcementService.publishScheduled(id, now)) log.info("Published scheduled announcement {}", id);
            } catch (Exception e) {
                log.error("Failed to publish scheduled announcement {}", id, e);
            }
        }
    }
}
