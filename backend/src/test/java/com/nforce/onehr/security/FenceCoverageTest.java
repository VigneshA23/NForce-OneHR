package com.nforce.onehr.security;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** What a fence may hold (V366), against the real catalogue: areas by ancestry, action types, self-service never. */
class FenceCoverageTest {

    private final PermissionCatalogue catalogue = PermissionCatalogue.loaded();

    private boolean allows(Set<String> areas, Set<String> actions, String module, String action) {
        return FenceCoverage.allows(areas, actions, catalogue.ancestry(module), action);
    }

    @Test
    void ancestry_runsFromTheTopLevelModuleDownToTheNodeItself() {
        assertEquals(List.of("mod.assets_expenses", "sub.expenses", "expenses"), catalogue.ancestry("expenses"));
        assertEquals(List.of("mod.payroll"), catalogue.ancestry("mod.payroll"));
        assertEquals(List.of("mod.talent", "compensation"), catalogue.ancestry("compensation"));
        assertEquals(List.of(), catalogue.ancestry("no_such_node"));
        assertTrue(catalogue.node("sub.expenses").isPresent());
        assertTrue(catalogue.node("mod.exit").isPresent());
    }

    @Test
    void anArea_coversEveryPermissionBeneathIt_andNothingElse() {
        Set<String> payroll = Set.of("mod.payroll", "mod.finance");
        assertTrue(allows(payroll, Set.of(), "payroll", "CONFIGURE"));
        // Compensation Bands sit under Talent & Performance (V367): they feed the bench cost view, not payroll.
        assertFalse(allows(payroll, Set.of(), "compensation", "EDIT"));
        assertTrue(allows(Set.of("mod.talent"), Set.of(), "compensation", "EDIT"));
        assertTrue(allows(payroll, Set.of(), "finance", "CONFIGURE"));
        assertFalse(allows(payroll, Set.of(), "kudos", "CREATE"));
        assertFalse(allows(payroll, Set.of(), "holidays", "VIEW"));
        // A sub-area covers its leaves only.
        assertTrue(allows(Set.of("sub.expenses"), Set.of(), "expenses_override", "APPROVE"));
        assertFalse(allows(Set.of("sub.expenses"), Set.of(), "assets", "APPROVE"));
    }

    @Test
    void actionTypes_narrowTheAreas_andWithoutAreasCoverEveryArea() {
        Set<String> reversals = Set.of("REVERT");
        assertTrue(allows(Set.of(), reversals, "leave", "REVERT"));
        assertTrue(allows(Set.of(), reversals, "approvals", "REVERT"));
        assertFalse(allows(Set.of(), reversals, "leave", "APPROVE"));

        Set<String> policyActions = Set.of("CREATE", "EDIT", "DELETE", "CONFIGURE", "ADJUST");
        assertTrue(allows(Set.of("leave"), policyActions, "leave", "ADJUST"));
        assertFalse(allows(Set.of("leave"), policyActions, "leave", "APPROVE"));
    }

    @Test
    void aFence_mustBeAboutSomething() {
        assertTrue(FenceCoverage.coversEverything(Set.of(), Set.of()));
        assertTrue(FenceCoverage.coversEverything(null, null));
        assertFalse(FenceCoverage.coversEverything(Set.of("mod.payroll"), Set.of()));
        assertFalse(FenceCoverage.coversEverything(Set.of(), Set.of("REVERT")));
    }

    @Test
    void selfServicePermissions_areNeverFenceable() {
        assertFalse(FenceCoverage.fenceable(catalogue.range("audit", "VIEW").orElseThrow()));
        assertFalse(FenceCoverage.fenceable(catalogue.range("audit", "EXPORT").orElseThrow()));
        assertTrue(FenceCoverage.fenceable(catalogue.range("payroll", "VIEW").orElseThrow()));
        assertTrue(FenceCoverage.fenceable(catalogue.range("leave", "APPROVE").orElseThrow()));
    }

    @Test
    void theSeededFences_coverTheRulesTheyWereSeededWith() {
        // V346/V347 rules against the V366 seed coverage: nothing seeded may fall outside.
        Set<String> payrollAreas = Set.of("mod.payroll", "mod.finance");
        for (String a : List.of("VIEW", "CONFIGURE")) assertTrue(allows(payrollAreas, Set.of(), "payroll", a));

        Set<String> policyAreas = Set.of("policies", "leave_configuration", "leave", "organization_shifts", "penalization",
                "regularization", "compensation_policy", "overtime", "approval_rules");
        Set<String> policyActions = Set.of("CREATE", "EDIT", "DELETE", "CONFIGURE", "ADJUST");
        for (String rule : List.of("policies:CREATE", "policies:EDIT", "policies:DELETE", "leave_configuration:EDIT",
                "leave_configuration:CONFIGURE", "leave:ADJUST", "organization_shifts:CONFIGURE", "penalization:CREATE",
                "penalization:EDIT", "penalization:DELETE", "regularization:CONFIGURE", "compensation_policy:CONFIGURE",
                "overtime:CONFIGURE", "approval_rules:CREATE", "approval_rules:EDIT", "approval_rules:DELETE", "approval_rules:CONFIGURE")) {
            String[] p = rule.split(":");
            assertTrue(allows(policyAreas, policyActions, p[0], p[1]), rule);
        }
        for (String module : List.of("leave", "attendance", "penalization", "expenses", "employees", "documents", "policies", "approvals"))
            assertTrue(allows(Set.of(), Set.of("REVERT"), module, "REVERT"), module);
    }
}
