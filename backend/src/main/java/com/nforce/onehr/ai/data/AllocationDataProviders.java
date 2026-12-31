package com.nforce.onehr.ai.data;

import com.nforce.onehr.ai.contract.AssistantRequestContext;
import com.nforce.onehr.dto.allocation.MyAllocationResponse;
import com.nforce.onehr.service.MyAllocationService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Optional;
import java.util.Set;

/** The caller's own current and upcoming project allocations. */
public final class AllocationDataProviders {

    private AllocationDataProviders() {}

    @Component
    @RequiredArgsConstructor
    public static class MyProjectAllocations implements AssistantDataProvider {

        private static final int MAX_ROWS = 10;

        private final MyAllocationService myAllocationService;

        @Override public String id() { return "allocations.my-projects"; }
        @Override public DataScope scope() { return DataScope.SELF; }
        @Override public String title() { return "Your current and upcoming project allocations"; }
        @Override public Set<String> authorities() { return EVERYONE; }
        @Override public Set<String> modules() { return Set.of("allocations", "my-allocations"); }

        @Override
        public Optional<String> fetch(AssistantRequestContext context) {
            List<MyAllocationResponse> mine = myAllocationService.myCurrentAndUpcoming(context.getActorEmail());
            if (mine == null) return Optional.empty();
            if (mine.isEmpty()) return Optional.of("You have no current or upcoming project allocation.");
            return Optional.of(LiveDataText.cappedList(mine, MAX_ROWS, "current or upcoming project allocation(s)", "first",
                    a -> "%s%s: %s, %s%% capacity, %s to %s%s".formatted(
                            a.getProjectName() != null ? a.getProjectName() : "Unnamed project",
                            a.getClientName() != null ? " (client " + a.getClientName() + ")" : "",
                            a.getStatus().name().toLowerCase(), a.getCapacityPercent(), a.getStartDate(), a.getEndDate() != null ? a.getEndDate() : "ongoing",
                            a.getProjectStatus() != null
                                    ? ", project " + a.getProjectStatus().name().toLowerCase().replace('_', ' ') : "")));
        }
    }
}
