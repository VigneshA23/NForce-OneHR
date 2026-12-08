package com.nforce.onehr.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDate;

/**
 * Daily probation job: "ending soon" reminders to the manager and HR, and once the end date has
 * passed with no decision either a "confirmation pending" notice or — when the policy says so —
 * automatic confirmation. Idempotent per end date (see ProbationService#runDaily), so an extension
 * re-arms the reminders for the new date.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class ProbationScheduler {

    private final ProbationService probationService;

    @Scheduled(cron = "${app.probation.daily.cron:0 30 7 * * *}")
    public void run() {
        try {
            int n = probationService.runDaily(LocalDate.now());
            if (n > 0) log.info("Probation job: {} reminder(s) / confirmation(s)", n);
        } catch (Exception ex) {
            log.error("Probation daily job failed", ex);
        }
    }
}
