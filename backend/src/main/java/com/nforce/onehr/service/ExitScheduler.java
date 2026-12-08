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
    private final ExitReminderService reminderService;
    private final ExitAccessService accessService;

    @Scheduled(cron = "${app.exit.escalation-cron:0 5 * * * *}")
    public void run() {
        try {
            int n = exitService.escalateOverdue(LocalDateTime.now());
            if (n > 0) log.info("Escalated {} overdue resignation(s)", n);
        } catch (Exception e) {
            log.error("Scheduled exit escalation failed", e);
        }
    }

    /** LWD minus 7 and minus 1 reminders (each sent once per case). */
    @Scheduled(cron = "${app.exit.lwd-reminder-cron:0 0 8 * * *}")
    public void remindLwd() {
        try {
            int n = reminderService.remind(LocalDate.now());
            if (n > 0) log.info("Sent {} last-working-day reminder(s)", n);
        } catch (Exception e) {
            log.error("Scheduled last-working-day reminder failed", e);
        }
    }

    /** US-E13: at 23:59 everyone whose last working day has come becomes Exited and their sessions end. */
    @Scheduled(cron = "${app.exit.access-cron:0 59 23 * * *}")
    public void exitEmployees() {
        try {
            int n = accessService.processExits(LocalDate.now());
            if (n > 0) log.info("Exited {} employee(s)", n);
        } catch (Exception e) {
            log.error("Scheduled employee exit failed", e);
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
