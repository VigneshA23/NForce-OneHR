package com.nforce.onehr.service;

import com.nforce.onehr.entity.User;
import com.nforce.onehr.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;

/**
 * TX-03 - once a day, when reminder emails are switched on in the tax settings: reminds employees that a declaration cut-off is
 * approaching (the FY cut-off 7 and 1 days ahead, the monthly cut-off 2 days ahead), and emails the payroll admins when declarations or
 * proofs are waiting for review. The employee email on approval or rejection is sent where the decision is made
 * ({@link TaxDeclarationService}). Same single-daily-cron shape as the other schedulers.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class TaxReminderScheduler {

    private final TaxSettingsService settings;
    private final JdbcTemplate jdbc;
    private final UserRepository userRepository;
    private final NotificationService notificationService;
    private final EmailService emailService;

    @Scheduled(cron = "${app.tax.reminder.cron:0 0 9 * * *}")
    public void run() {
        try {
            runOn(LocalDate.now());
        } catch (Exception e) {
            log.error("Scheduled tax reminders failed", e);
        }
    }

    void runOn(LocalDate today) {
        TaxSettingsService.Settings s = settings.get();
        if (!s.remindersEnabled()) return;

        String cutoffNote = cutoffReminder(today, declarationCloses(), s.monthlyCutoffDay());
        if (cutoffNote != null) {
            List<Object[]> people = jdbc.query("SELECT u.id, u.email, e.full_name FROM users u JOIN employees e ON e.user_id = u.id WHERE u.is_active = true AND u.deleted_at IS NULL",
                    (rs, i) -> new Object[]{rs.getObject(1, java.util.UUID.class), rs.getString(2), rs.getString(3)});
            for (Object[] p : people) {
                notificationService.send((java.util.UUID) p[0], "TAX_PROOF", "Tax declaration cut-off", cutoffNote, "/myfinances/tax/declaration");
                emailService.sendTaxEmail((String) p[1], (String) p[2], "Tax declaration cut-off", "Tax declaration cut-off", cutoffNote);
            }
            log.info("Sent tax cut-off reminders to {} employee(s)", people.size());
        }

        int approvals = jdbc.queryForObject("SELECT count(*) FROM tax_declaration WHERE approval_status IN ('PENDING', 'CHANGE_PENDING')", Integer.class);
        int proofs = jdbc.queryForObject("SELECT count(*) FROM tax_declaration d WHERE d.proof_status = 'PENDING' AND EXISTS (SELECT 1 FROM tax_proof p WHERE p.declaration_id = d.id)", Integer.class);
        if (approvals + proofs > 0) {
            String msg = "Waiting for your review: " + approvals + " declaration(s) and " + proofs + " proof(s).";
            for (User admin : userRepository.findActiveSuperAdmins()) {
                notificationService.send(admin.getId(), "TAX_PROOF", "Tax declarations pending review", msg, "/finances?tab=proofs");
                emailService.sendTaxEmail(admin.getEmail(), admin.getEmail(), "Tax declarations pending review", "Pending tax items", msg,
                        "Declarations", String.valueOf(approvals), "Proofs", String.valueOf(proofs));
            }
        }
    }

    private LocalDate declarationCloses() {
        List<LocalDate> d = jdbc.query("SELECT closes_on FROM tax_window WHERE kind = 'DECLARATION'", (rs, i) -> rs.getObject(1, LocalDate.class));
        return d.isEmpty() ? null : d.get(0);
    }

    /** The reminder text for today, or null when no cut-off is close enough. */
    static String cutoffReminder(LocalDate today, LocalDate fyCutoff, int monthlyCutoffDay) {
        if (fyCutoff != null && !today.isAfter(fyCutoff)) {
            long days = ChronoUnit.DAYS.between(today, fyCutoff);
            if (days == 7 || days == 1) return "The investment declaration cut-off is " + fyCutoff + " (" + days + " day" + (days == 1 ? "" : "s") + " left). Declare your investments before then.";
        }
        if (today.getDayOfMonth() == Math.max(1, monthlyCutoffDay - 2)) {
            return "Declarations made after day " + monthlyCutoffDay + " of this month count from next month's TDS.";
        }
        return null;
    }
}
