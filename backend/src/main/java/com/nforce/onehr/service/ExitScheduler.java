package com.nforce.onehr.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.LocalDateTime;

/** Hourly: escalate unreviewed resignations. Daily: remind owners of overdue clearance tasks. */
@Component
@RequiredArgsConstructor
@Slf4j
public class ExitScheduler {

    private final ExitService exitService;
    private final ExitClearanceService clearanceService;

    @Scheduled(cron = "${app.exit.escalation-cron:0 5 * * * *}")
    public void run() {
        try {
            int n = exitService.escalateOverdue(LocalDateTime.now());
            if (n > 0) log.info("Escalated {} overdue resignation(s)", n);
        } catch (Exception e) {
            log.error("Scheduled exit escalation failed", e);
        }
    }

    /** Each task is reminded at most once a day (last_reminded_on), so a restart cannot double-send. */
    @Scheduled(cron = "${app.exit.clearance-reminder-cron:0 0 9 * * *}")
    public void remindClearance() {
        try {
            int n = clearanceService.remindOverdue(LocalDate.now());
            if (n > 0) log.info("Reminded owners of {} overdue clearance task(s)", n);
        } catch (Exception e) {
            log.error("Scheduled clearance reminder failed", e);
        }
    }
}
