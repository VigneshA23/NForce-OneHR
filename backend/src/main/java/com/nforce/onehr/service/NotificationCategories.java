package com.nforce.onehr.service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The category each notification type is shown and filtered under. By prefix, so a new type in a known family
 * lands in the right place. The frontend shows the category sent with each notification; it does not decide it.
 */
public final class NotificationCategories {

    public static final String GENERAL = "General";

    private static final Map<String, List<String>> PREFIXES = new LinkedHashMap<>();
    static {
        PREFIXES.put("Leave & Attendance", List.of("LEAVE_", "COMP_OFF_", "HOLIDAY_", "ATTENDANCE", "REGULARIZATION_", "OVERTIME_", "OT_",
                "PENALIZATION_", "WFH_", "WEB_CLOCK_IN"));
        PREFIXES.put("Expense & Assets", List.of("EXPENSE_", "ASSET_"));
        PREFIXES.put("Payroll & Tax", List.of("PAYROLL", "PAYSLIP", "TAX_", "PREVIOUS_INCOME", "LOP_", "LOAN_", "SALARY_"));
        PREFIXES.put("Documents & Policies", List.of("DOCUMENT_", "POLICY_", "HELP_CONTENT_", "ANNOUNCEMENT"));
        PREFIXES.put("Helpdesk", List.of("HELPDESK_"));
        PREFIXES.put("Projects & Skills", List.of("PROJECT_", "ALLOCATION_", "BENCH_", "OPPORTUNITY_", "SKILL_"));
        PREFIXES.put("Onboarding & Exit", List.of("ONBOARDING_", "PROBATION_", "EXIT_"));
        PREFIXES.put("Recognition", List.of("KUDOS", "BIRTHDAY", "WORK_ANNIVERSARY"));
        PREFIXES.put("Account & Security", List.of("ACCOUNT", "SECURITY", "GOVERNANCE", "ROLE_", "ORG_UPDATE", "PROFILE_", "REVERT"));
    }

    private NotificationCategories() { }

    public static String of(String type) {
        if (type == null) return GENERAL;
        for (Map.Entry<String, List<String>> e : PREFIXES.entrySet()) {
            if (e.getValue().stream().anyMatch(type::startsWith)) return e.getKey();
        }
        return GENERAL;
    }

    /** The type prefixes of a category; empty for General or an unknown name. */
    static List<String> prefixes(String category) {
        return PREFIXES.getOrDefault(category, List.of());
    }

    static List<String> allPrefixes() {
        return PREFIXES.values().stream().flatMap(List::stream).toList();
    }
}
