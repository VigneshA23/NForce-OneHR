package com.nforce.onehr.ai.data;

import com.nforce.onehr.ai.contract.AssistantRequestContext;
import com.nforce.onehr.dto.probation.ProbationDtos.ListResponse;
import com.nforce.onehr.service.ProbationService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Optional;
import java.util.Set;

/** Probation across the organisation. The caller's own probation is part of {@code PeopleDataProviders.MyProfile}. */
public final class ProbationDataProviders {

    private ProbationDataProviders() {}

    /** The Probation view of the Onboarding page, behind the same grant as its endpoint. */
    @Component
    @RequiredArgsConstructor
    public static class ProbationSummary implements AssistantDataProvider {

        private static final int MAX_ROWS = 10;

        private final ProbationService probationService;

        @Override public String id() { return "org-probation.summary"; }
        @Override public DataScope scope() { return DataScope.ORGANISATION; }
        @Override public String title() { return "Probation across the organisation, and whose is ending soon"; }
        @Override public Set<String> authorities() { return Set.of("employees:VIEW:ALL"); }
        @Override public Set<String> modules() { return Set.of("probation", "org-probation"); }

        @Override
        public Optional<String> fetch(AssistantRequestContext context) {
            ListResponse soon = probationService.list("ENDING_SOON");
            if (soon == null || soon.stats() == null) return Optional.empty();
            var s = soon.stats();
            String counts = "On probation: %d. Ending soon: %d. Overdue for a decision: %d. Confirmed in the last 30 days: %d."
                    .formatted(s.onProbation(), s.endingSoon(), s.overdue(), s.confirmedLast30Days());
            if (soon.rows().isEmpty()) return Optional.of(counts);
            return Optional.of(counts + "\n" + LiveDataText.cappedList(soon.rows(), MAX_ROWS,
                    "employee(s) whose probation ends soon", "earliest",
                    r -> r.fullName() + ": ends " + r.probationEndDate()));
        }
    }
}
