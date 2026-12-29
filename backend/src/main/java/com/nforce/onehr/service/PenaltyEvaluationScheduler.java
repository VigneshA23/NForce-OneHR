package com.nforce.onehr.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Section 45: the first/only background job in this codebase. Before this class, Penalization
 * Policy evaluation ran exclusively inside {@link ExceptionService#getExceptionsForCaller} — a
 * synchronous side effect of loading the Exceptions/Penalties dashboard, with no scheduler
 * anywhere (confirmed by a full-codebase search for {@code @Scheduled}/{@code @EnableScheduling}).
 * This job runs the exact same detection/evaluation pipeline
 * ({@link ExceptionService#runScheduledPenaltyEvaluation}) — no second engine, no duplicate
 * detection logic — so penalties are still produced even on a day nobody opens that dashboard.
 * {@link AttendancePenaltyEvaluationService}'s existing duplicate guard makes re-running this (or
 * a dashboard load re-detecting the same occurrence) safe — no double penalties.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class PenaltyEvaluationScheduler {

    private final ExceptionService exceptionService;
    private final EarlyWarningService earlyWarningService;
    private final PenaltyEmailService penaltyEmailService;

    @Value("${app.attendance.penalty-evaluation.lookback-days:60}")
    private int lookbackDays;

    // Once daily, 17:50 IST the same evening rather than after midnight (ONEHR-487) — running
    // same-day (not at 2 AM the next calendar day) is what lets exception emails,
    // LEAVE_ATTENDANCE_CONFLICT included, reach the employee on the day the conflict happened
    // instead of "the following day". Zone is pinned to IST (same property as the leave jobs) so
    // the time doesn't depend on the server's default zone. Configurable so ops can move it
    // without a redeploy, same convention as RegularizationService's @Value-backed windows.
    @Scheduled(cron = "${app.attendance.penalty-evaluation.cron:0 16 19 * * *}",
               zone = "${app.attendance.zone:Asia/Kolkata}")
    public void run() {
        log.info("Running scheduled attendance penalty evaluation (lookback={} days)", lookbackDays);
        try {
            exceptionService.runScheduledPenaltyEvaluation(lookbackDays);
        } catch (Exception e) {
            // Never let a scheduled-job failure surface as an unhandled exception in the
            // scheduler thread — log and let the next scheduled run retry.
            log.error("Scheduled attendance penalty evaluation failed", e);
        }
        // Separate try/catch: a failure evaluating penalties above must never suppress emailing
        // occurrences that were already detected (by this run or an earlier dashboard load) and
        // are still waiting on notifiedAt — and vice versa.
        try {
            exceptionService.notifyUnnotifiedExceptions();
        } catch (Exception e) {
            log.error("Scheduled attendance exception notification failed", e);
        }
        // Penalty emails, paced and one per employee (see PenaltyEmailService). After evaluation, so
        // tonight's penalties go out tonight; own try/catch like the steps around it.
        try {
            penaltyEmailService.sendPending();
        } catch (Exception e) {
            log.error("Scheduled penalty email run failed", e);
        }
        // PN-03: after detection, so the counts are current. Its own try/catch - a warning failure
        // must never affect penalties or exception emails above.
        try {
            earlyWarningService.runNightly();
        } catch (Exception e) {
            log.error("Scheduled early-warning run failed", e);
        }
    }
}
