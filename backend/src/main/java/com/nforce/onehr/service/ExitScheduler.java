package com.nforce.onehr.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;

/** Hourly: escalate resignations the reporting manager has not reviewed within the SLA. */
@Component
@RequiredArgsConstructor
@Slf4j
public class ExitScheduler {

    private final ExitService exitService;

    @Scheduled(cron = "${app.exit.escalation-cron:0 5 * * * *}")
    public void run() {
        try {
            int n = exitService.escalateOverdue(LocalDateTime.now());
            if (n > 0) log.info("Escalated {} overdue resignation(s)", n);
        } catch (Exception e) {
            log.error("Scheduled exit escalation failed", e);
        }
    }
}
