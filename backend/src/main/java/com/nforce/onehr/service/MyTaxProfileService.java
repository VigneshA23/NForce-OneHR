package com.nforce.onehr.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nforce.onehr.entity.User;
import com.nforce.onehr.repository.EmployeeRepository;
import com.nforce.onehr.repository.StatutoryRuleRepository;
import com.nforce.onehr.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * US-F04 / US-F06 self-service reads and the regime switch. Identity always comes from the login
 * token. No row in {@code employee_tax_regime} means New Regime; a missing/empty window row means
 * the window is closed (HR sets it).
 */
@Service
@RequiredArgsConstructor
public class MyTaxProfileService {

    /** {@code canChoose} is false when only the payroll admin may set the regime (TX-03); {@code newJoiner} when the new-joiner period applies. */
    public record RegimeView(String regime, boolean isDefault, boolean windowOpen, LocalDate opensOn, LocalDate closesOn, boolean canChoose, boolean newJoiner) {}

    private final JdbcTemplate jdbc;
    private final UserRepository userRepository;
    private final EmployeeRepository employeeRepository;
    private final StatutoryRuleRepository statutoryRuleRepository;
    private final AuditService auditService;
    private final ObjectMapper objectMapper;
    private final TaxSettingsService settings;

    /** Monthly gross above this makes the caller "Not Eligible" for ESI; null when no ESI rule is configured. */
    @Transactional(readOnly = true)
    public BigDecimal esiWageCeiling(String actorEmail) {
        UUID id = user(actorEmail).getId();
        return employeeRepository.findById(id)
                .filter(e -> e.getLocation() != null)
                .flatMap(e -> statutoryRuleRepository.findEffectiveAt(e.getLocation().getCountry(), "ESI", LocalDate.now()))
                .map(r -> {
                    try { return new BigDecimal(objectMapper.readTree(r.getSlabConfig()).get("wageCeiling").asText()); }
                    catch (Exception ex) { return null; }
                })
                .orElse(null);
    }

    @Transactional(readOnly = true)
    public RegimeView regime(String actorEmail) {
        UUID id = user(actorEmail).getId();
        List<String> own = jdbc.queryForList("SELECT regime FROM employee_tax_regime WHERE employee_user_id = ?", String.class, id);
        List<LocalDate[]> w = jdbc.query("SELECT opens_on, closes_on FROM tax_regime_window WHERE id = 1",
                (rs, i) -> new LocalDate[]{ rs.getObject(1, LocalDate.class), rs.getObject(2, LocalDate.class) });
        LocalDate opens = w.isEmpty() ? null : w.get(0)[0], closes = w.isEmpty() ? null : w.get(0)[1];
        LocalDate today = LocalDate.now();
        boolean unlocked = jdbc.queryForObject("SELECT count(*) FROM employee_tax_regime_unlock WHERE employee_user_id = ?", Integer.class, id) > 0;
        TaxSettingsService.Settings s = settings.get();
        LocalDate joined = employeeRepository.findById(id).map(e -> e.getJoiningDate()).orElse(null);
        boolean newJoiner = TaxDeclarationService.isNewJoiner(today, joined, s.newJoinerRegimeDays(), s.newJoinerRegimeFinalCutoff());
        boolean open = unlocked || newJoiner || (opens != null && closes != null && !today.isBefore(opens) && !today.isAfter(closes));
        return new RegimeView(own.isEmpty() ? "NEW" : own.get(0), own.isEmpty(), open, opens, closes, s.allowRegimeChoice(), newJoiner);
    }

    @Transactional
    public RegimeView setRegime(String actorEmail, String regime) {
        if (!"OLD".equals(regime) && !"NEW".equals(regime)) throw new IllegalArgumentException("regime must be OLD or NEW");
        RegimeView before = regime(actorEmail);
        if (!before.canChoose()) throw new AccessDeniedException("Your tax regime is set by the payroll admin");
        if (!before.windowOpen()) throw new AccessDeniedException("The tax regime window is closed");
        UUID id = user(actorEmail).getId();
        jdbc.update("INSERT INTO employee_tax_regime (employee_user_id, regime) VALUES (?, ?) "
                + "ON CONFLICT (employee_user_id) DO UPDATE SET regime = EXCLUDED.regime, updated_at = now()", id, regime);
        jdbc.update("DELETE FROM employee_tax_regime_unlock WHERE employee_user_id = ?", id); // one-time unlock is used up
        auditService.log(id, "TAX_REGIME_CHANGED", id, "{\"regime\":\"" + before.regime() + "\"}", "{\"regime\":\"" + regime + "\"}");
        return regime(actorEmail);
    }

    /** TX-03: the payroll admin sets an employee's regime - the only way when employees may not opt in or out themselves. Audited. */
    @Transactional
    public void setRegimeByAdmin(UUID actor, UUID employeeId, String regime) {
        if (!"OLD".equals(regime) && !"NEW".equals(regime)) throw new IllegalArgumentException("regime must be OLD or NEW");
        List<String> own = jdbc.queryForList("SELECT regime FROM employee_tax_regime WHERE employee_user_id = ?", String.class, employeeId);
        String before = own.isEmpty() ? "NEW" : own.get(0);
        jdbc.update("INSERT INTO employee_tax_regime (employee_user_id, regime) VALUES (?, ?) "
                + "ON CONFLICT (employee_user_id) DO UPDATE SET regime = EXCLUDED.regime, updated_at = now()", employeeId, regime);
        auditService.log(actor, "TAX_REGIME_SET_BY_ADMIN", employeeId, "{\"regime\":\"" + before + "\"}", "{\"regime\":\"" + regime + "\"}");
    }

    /** US-F06: Super Admin lets one employee change regime outside the window, once. */
    @Transactional
    public void unlock(UUID actor, UUID employeeId) {
        jdbc.update("INSERT INTO employee_tax_regime_unlock (employee_user_id, unlocked_by) VALUES (?, ?) "
                + "ON CONFLICT (employee_user_id) DO UPDATE SET unlocked_by = EXCLUDED.unlocked_by, unlocked_at = now()", employeeId, actor);
        auditService.log(actor, "TAX_REGIME_UNLOCKED", employeeId, null, null);
    }

    /** The configured regime-change window as the admin Windows card shows it (dates null when never set). */
    @Transactional(readOnly = true)
    public TaxDeclarationService.WindowView regimeWindow() {
        List<LocalDate[]> w = jdbc.query("SELECT opens_on, closes_on FROM tax_regime_window WHERE id = 1",
                (rs, i) -> new LocalDate[]{ rs.getObject(1, LocalDate.class), rs.getObject(2, LocalDate.class) });
        LocalDate o = w.isEmpty() ? null : w.get(0)[0], c = w.isEmpty() ? null : w.get(0)[1];
        LocalDate today = LocalDate.now();
        boolean open = o != null && c != null && !today.isBefore(o) && !today.isAfter(c);
        return new TaxDeclarationService.WindowView("REGIME", open, o, c, false);
    }

    @Transactional
    public void setWindow(String actorEmail, LocalDate opensOn, LocalDate closesOn) {
        if (opensOn == null || closesOn == null || closesOn.isBefore(opensOn))
            throw new IllegalArgumentException("closesOn must be on or after opensOn");
        jdbc.update("INSERT INTO tax_regime_window (id, opens_on, closes_on) VALUES (1, ?, ?) "
                + "ON CONFLICT (id) DO UPDATE SET opens_on = EXCLUDED.opens_on, closes_on = EXCLUDED.closes_on", opensOn, closesOn);
        UUID id = user(actorEmail).getId();
        auditService.log(id, "TAX_REGIME_WINDOW_SET", id, null, "{\"opensOn\":\"" + opensOn + "\",\"closesOn\":\"" + closesOn + "\"}");
    }

    private User user(String email) {
        return userRepository.findByEmail(email).orElseThrow(() -> new IllegalStateException("Actor not found"));
    }
}
