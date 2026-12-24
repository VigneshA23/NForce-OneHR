package com.nforce.onehr.controller;

import org.junit.jupiter.api.Test;
import org.springframework.expression.spel.standard.SpelExpressionParser;
import org.springframework.expression.spel.support.StandardEvaluationContext;
import org.springframework.security.access.prepost.PreAuthorize;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Who can reach the probation endpoints. Evaluates each method's real @PreAuthorize expression against
 * a set of granted authorities, so the test follows the annotation rather than restating it.
 */
class ProbationControllerAccessTest {

    /** An HR Admin role narrowed to the team view of the employee master, as on the dev environment. */
    private static final Set<String> HR_WITH_TEAM_VIEW =
            Set.of("employees:VIEW:TEAM", "employees:EDIT:ALL", "onboarding:VIEW:ALL");
    private static final Set<String> SUPER_ADMIN = Set.of("employees:VIEW:ALL", "employees:EDIT:ALL");
    private static final Set<String> MANAGER = Set.of("employees:VIEW:TEAM");
    private static final Set<String> ONBOARDING_VIEWER = Set.of("onboarding:VIEW:ALL");

    @Test
    void hrWhoRunsOnboardingCanReadAndActOnProbationWithoutTheFullEmployeeMasterView() {
        for (String m : new String[]{"settings", "defaultEndDate", "list", "detail",
                "updateSettings", "setEndDate", "extend", "confirm"}) {
            assertTrue(allows(m, HR_WITH_TEAM_VIEW), m + " should be open to HR with onboarding:VIEW:ALL + employees:EDIT:ALL");
        }
    }

    @Test
    void anOnboardingViewerCanReadButNotChangeProbation() {
        for (String m : new String[]{"settings", "defaultEndDate", "list", "detail"}) {
            assertTrue(allows(m, ONBOARDING_VIEWER), m);
        }
        for (String m : new String[]{"updateSettings", "setEndDate", "extend", "confirm"}) {
            assertFalse(allows(m, ONBOARDING_VIEWER), m);
        }
    }

    @Test
    void superAdminKeepsFullAccess() {
        for (String m : new String[]{"settings", "defaultEndDate", "list", "detail",
                "updateSettings", "setEndDate", "extend", "confirm"}) {
            assertTrue(allows(m, SUPER_ADMIN), m);
        }
    }

    @Test
    void aManagerWithOnlyTheTeamViewIsStillKeptOut() {
        for (String m : new String[]{"settings", "list", "detail", "setEndDate", "extend", "confirm"}) {
            assertFalse(allows(m, MANAGER), m);
        }
    }

    private static boolean allows(String methodName, Set<String> authorities) {
        Method method = Arrays.stream(ProbationController.class.getDeclaredMethods())
                .filter(m -> m.getName().equals(methodName)).findFirst()
                .orElseThrow(() -> new AssertionError("no method " + methodName));
        PreAuthorize gate = method.getAnnotation(PreAuthorize.class);
        assertNotNull(gate, methodName + " must be gated");
        Boolean ok = new SpelExpressionParser().parseExpression(gate.value())
                .getValue(new StandardEvaluationContext(new Root(authorities)), Boolean.class);
        return Boolean.TRUE.equals(ok);
    }

    /** The one SpEL function these gates use. */
    public record Root(Set<String> authorities) {
        public boolean hasAuthority(String a) { return authorities.contains(a); }
    }
}
