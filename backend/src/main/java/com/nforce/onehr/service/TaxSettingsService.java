package com.nforce.onehr.service;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * TX-03 - the tax and deduction settings (declaration cut-offs, approvals, reminders, proofs, regime choice and Professional Tax).
 * One global row while there is one pay group. The windows themselves (declaration, proof, regime) stay where US-F17 keeps them.
 * Every change is audited with the before and after values.
 */
@Service
@RequiredArgsConstructor
public class TaxSettingsService {

    public record Settings(int monthlyCutoffDay, int newJoinerDeclarationDays, LocalDate newJoinerDeclarationFinalCutoff,
                           boolean requireApprovalForChanges, boolean allowLateDeclarations, boolean requireApprovalForLate,
                           boolean remindersEnabled, boolean proofsRequired, boolean allowRegimeChoice,
                           int newJoinerRegimeDays, LocalDate newJoinerRegimeFinalCutoff, boolean professionalTaxEnabled) {
        public static Settings defaults() {
            return new Settings(22, 30, null, false, false, true, false, true, true, 30, null, true);
        }
    }

    /** What a save returns: the stored settings plus best-practice warnings (never blocking). */
    public record SaveResult(Settings settings, List<String> warnings) {}

    private final JdbcTemplate jdbc;
    private final AuditService auditService;

    @Transactional(readOnly = true)
    public Settings get() {
        List<Settings> rows = jdbc.query("SELECT monthly_cutoff_day, new_joiner_declaration_days, new_joiner_declaration_final_cutoff, "
                + "require_approval_for_changes, allow_late_declarations, require_approval_for_late, reminders_enabled, proofs_required, "
                + "allow_regime_choice, new_joiner_regime_days, new_joiner_regime_final_cutoff, professional_tax_enabled FROM tax_settings WHERE id = 1",
                (rs, i) -> new Settings(rs.getInt(1), rs.getInt(2), rs.getObject(3, LocalDate.class), rs.getBoolean(4), rs.getBoolean(5),
                        rs.getBoolean(6), rs.getBoolean(7), rs.getBoolean(8), rs.getBoolean(9), rs.getInt(10), rs.getObject(11, LocalDate.class), rs.getBoolean(12)));
        return rows.isEmpty() ? Settings.defaults() : rows.get(0);
    }

    public boolean professionalTaxEnabled() { return get().professionalTaxEnabled(); }

    @Transactional
    public SaveResult save(UUID actor, Settings s) {
        if (s.monthlyCutoffDay() < 1 || s.monthlyCutoffDay() > 28) throw new IllegalArgumentException("The monthly cut-off day must be between 1 and 28");
        if (s.newJoinerDeclarationDays() < 0 || s.newJoinerRegimeDays() < 0) throw new IllegalArgumentException("Days after joining cannot be negative");
        Settings before = get();
        jdbc.update("INSERT INTO tax_settings (id, monthly_cutoff_day, new_joiner_declaration_days, new_joiner_declaration_final_cutoff, require_approval_for_changes, "
                        + "allow_late_declarations, require_approval_for_late, reminders_enabled, proofs_required, allow_regime_choice, new_joiner_regime_days, "
                        + "new_joiner_regime_final_cutoff, professional_tax_enabled, updated_by) VALUES (1,?,?,?,?,?,?,?,?,?,?,?,?,?) "
                        + "ON CONFLICT (id) DO UPDATE SET monthly_cutoff_day = EXCLUDED.monthly_cutoff_day, new_joiner_declaration_days = EXCLUDED.new_joiner_declaration_days, "
                        + "new_joiner_declaration_final_cutoff = EXCLUDED.new_joiner_declaration_final_cutoff, require_approval_for_changes = EXCLUDED.require_approval_for_changes, "
                        + "allow_late_declarations = EXCLUDED.allow_late_declarations, require_approval_for_late = EXCLUDED.require_approval_for_late, "
                        + "reminders_enabled = EXCLUDED.reminders_enabled, proofs_required = EXCLUDED.proofs_required, allow_regime_choice = EXCLUDED.allow_regime_choice, "
                        + "new_joiner_regime_days = EXCLUDED.new_joiner_regime_days, new_joiner_regime_final_cutoff = EXCLUDED.new_joiner_regime_final_cutoff, "
                        + "professional_tax_enabled = EXCLUDED.professional_tax_enabled, updated_at = now(), updated_by = EXCLUDED.updated_by",
                s.monthlyCutoffDay(), s.newJoinerDeclarationDays(), s.newJoinerDeclarationFinalCutoff(), s.requireApprovalForChanges(), s.allowLateDeclarations(),
                s.requireApprovalForLate(), s.remindersEnabled(), s.proofsRequired(), s.allowRegimeChoice(), s.newJoinerRegimeDays(),
                s.newJoinerRegimeFinalCutoff(), s.professionalTaxEnabled(), actor);
        auditService.log(actor, "TAX_SETTINGS_UPDATED", actor, json(before), json(s));
        return new SaveResult(s, warnings(s));
    }

    /** The proof cut-off should sit at least 30 days after the declaration cut-off (best practice, not enforced). */
    @Transactional(readOnly = true)
    public List<String> warnings(Settings s) {
        List<String> out = new ArrayList<>();
        out.addAll(proofCutoffWarning(windowClose("DECLARATION"), windowClose("PROOF")));
        return out;
    }

    private LocalDate windowClose(String kind) {
        List<LocalDate> d = jdbc.query("SELECT closes_on FROM tax_window WHERE kind = ?", (rs, i) -> rs.getObject(1, LocalDate.class), kind);
        return d.isEmpty() ? null : d.get(0);
    }

    public static List<String> proofCutoffWarning(LocalDate declarationCutoff, LocalDate proofCutoff) {
        if (declarationCutoff != null && proofCutoff != null && proofCutoff.isBefore(declarationCutoff.plusDays(30))) {
            return List.of("The proof cut-off is less than 30 days after the declaration cut-off. Best practice is to leave employees at least 30 days to collect proofs.");
        }
        return List.of();
    }

    private static String json(Settings s) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("monthlyCutoffDay", s.monthlyCutoffDay());
        m.put("newJoinerDeclarationDays", s.newJoinerDeclarationDays());
        m.put("newJoinerDeclarationFinalCutoff", s.newJoinerDeclarationFinalCutoff() == null ? null : s.newJoinerDeclarationFinalCutoff().toString());
        m.put("requireApprovalForChanges", s.requireApprovalForChanges());
        m.put("allowLateDeclarations", s.allowLateDeclarations());
        m.put("requireApprovalForLate", s.requireApprovalForLate());
        m.put("remindersEnabled", s.remindersEnabled());
        m.put("proofsRequired", s.proofsRequired());
        m.put("allowRegimeChoice", s.allowRegimeChoice());
        m.put("newJoinerRegimeDays", s.newJoinerRegimeDays());
        m.put("newJoinerRegimeFinalCutoff", s.newJoinerRegimeFinalCutoff() == null ? null : s.newJoinerRegimeFinalCutoff().toString());
        m.put("professionalTaxEnabled", s.professionalTaxEnabled());
        StringBuilder b = new StringBuilder("{");
        m.forEach((k, v) -> { if (b.length() > 1) b.append(','); b.append('"').append(k).append("\":").append(v == null ? "null" : v instanceof String ? "\"" + v + "\"" : v); });
        return b.append('}').toString();
    }
}
