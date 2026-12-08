package com.nforce.onehr.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.UUID;

/**
 * LV-12: every 15 minutes, leave approval levels past their SLA move to the next level (or HR). Each level is
 * escalated in its own transaction, so one failure never holds back the rest.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class LeaveApprovalEscalationScheduler {

    private final LeaveApprovalChainService approvalChain;

    @Scheduled(cron = "${app.leave.approval-escalation.cron:0 */15 * * * *}")
    public void run() {
        Instant now = Instant.now();
        int escalated = 0;
        try {
            for (UUID stepId : approvalChain.overdueStepIds(now)) {
                try {
                    if (approvalChain.escalate(stepId, now)) escalated++;
                } catch (Exception e) {
                    log.error("Escalating leave approval level {} failed", stepId, e);
                }
            }
        } catch (Exception e) {
            log.error("Scheduled leave approval escalation failed", e);
        }
        if (escalated > 0) log.info("Escalated {} overdue leave approval level(s)", escalated);
    }
}
