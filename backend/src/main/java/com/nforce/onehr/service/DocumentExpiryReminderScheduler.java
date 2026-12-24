package com.nforce.onehr.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.ZoneId;

/** Once a day: reminds employees whose verified documents expire within 60, 30 and 7 days (each once per document). */
@Component
@RequiredArgsConstructor
@Slf4j
public class DocumentExpiryReminderScheduler {

    private final DocumentService documentService;

    @Value("${app.attendance.zone:Asia/Kolkata}")
    private String zone;

    @Scheduled(cron = "${app.documents.expiry-reminder-cron:0 0 9 * * *}", zone = "${app.attendance.zone:Asia/Kolkata}")
    public void run() {
        try {
            int n = documentService.sendExpiryReminders(LocalDate.now(ZoneId.of(zone)));
            if (n > 0) log.info("Sent {} document expiry reminder(s)", n);
        } catch (Exception e) {
            log.error("Scheduled document expiry reminders failed", e);
        }
    }
}
