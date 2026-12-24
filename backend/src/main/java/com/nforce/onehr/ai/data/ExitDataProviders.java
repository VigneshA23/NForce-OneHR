package com.nforce.onehr.ai.data;

import com.nforce.onehr.ai.contract.AssistantRequestContext;
import com.nforce.onehr.dto.exit.ExitDtos.ClearanceTaskDto;
import com.nforce.onehr.dto.exit.ExitDtos.Dashboard;
import com.nforce.onehr.dto.exit.ExitDtos.ExitCaseDto;
import com.nforce.onehr.dto.exit.ExitDtos.MyExit;
import com.nforce.onehr.entity.ExitCase;
import com.nforce.onehr.service.ExitService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Where an exit stands: the caller's own, their team's, and the organisation's counts.
 *
 * <p>Status, dates and clearance progress only. The same DTOs also carry resignation reasons, manager and
 * HR comments, rehire eligibility, personal contact details, clearance dues and settlement amounts; none
 * of those may be written to the prompt, which goes to a third party.
 */
public final class ExitDataProviders {

    private static final int MAX_ROWS = 10;

    private ExitDataProviders() {}

    /** The caller's own exit request, as the Exit page's My Exit view shows it. */
    @Component
    @RequiredArgsConstructor
    public static class MyExitStatus implements AssistantDataProvider {

        private final ExitService exitService;

        @Override public String id() { return "exit.my-status"; }
        @Override public DataScope scope() { return DataScope.SELF; }
        @Override public String title() { return "Your own exit (resignation) status"; }
        @Override public Set<String> authorities() { return EVERYONE; }
        @Override public Set<String> modules() { return Set.of("exit", "my-exit"); }

        @Override
        public Optional<String> fetch(AssistantRequestContext context) {
            MyExit mine = exitService.mine(context.getActorEmail());
            if (mine == null) return Optional.empty();
            if (mine.active() == null) {
                return Optional.of(mine.history().isEmpty()
                        ? "You have no exit request, now or in the past."
                        : "You have no active exit request. Latest past request: "
                                + summary(mine.history().get(0)) + ".");
            }
            StringBuilder out = new StringBuilder("Your active exit request: ").append(summary(mine.active().exitCase()));
            List<ClearanceTaskDto> tasks = mine.active().clearance();
            if (tasks != null && !tasks.isEmpty()) {
                List<ClearanceTaskDto> open = tasks.stream().filter(t -> "PENDING".equals(t.status())).toList();
                out.append("\nClearance tasks still pending: ").append(open.size()).append(" of ").append(tasks.size());
                open.stream().limit(MAX_ROWS).forEach(t -> out.append("\n- ").append(t.title())
                        .append(t.dueDate() != null ? ", due " + t.dueDate() : "")
                        .append(t.overdue() ? " (overdue)" : ""));
            }
            return Optional.of(out.toString());
        }
    }

    /** Exit cases of the people reporting to the caller, as the Exit page's team view lists them. */
    @Component
    @RequiredArgsConstructor
    public static class TeamExits implements AssistantDataProvider {

        private final ExitService exitService;

        @Override public String id() { return "team-exits.cases"; }
        @Override public DataScope scope() { return DataScope.TEAM; }
        @Override public String title() { return "Exit requests in your team"; }
        @Override public Set<String> authorities() { return Set.of("employees:VIEW:TEAM"); }
        @Override public Set<String> modules() { return Set.of("exit", "team-exits"); }

        @Override
        public Optional<String> fetch(AssistantRequestContext context) {
            List<ExitCaseDto> cases = exitService.team(context.getActorEmail());
            if (cases == null || cases.isEmpty()) return Optional.of("Nobody in your team has an exit request.");
            return Optional.of(LiveDataText.cappedList(cases, MAX_ROWS, "exit request(s) in your team", "most recent",
                    c -> c.employeeName() + ": " + summary(c)));
        }
    }

    /** The organisation's exit counts, from the Exit page's own dashboard. */
    @Component
    @RequiredArgsConstructor
    public static class OrgExitSummary implements AssistantDataProvider {

        private final ExitService exitService;

        @Override public String id() { return "org-exits.summary"; }
        @Override public DataScope scope() { return DataScope.ORGANISATION; }
        @Override public String title() { return "Exit cases across the organisation, in figures"; }
        @Override public Set<String> authorities() { return Set.of("exit_management:VIEW:ALL"); }
        @Override public Set<String> modules() { return Set.of("exit", "org-exits"); }

        @Override
        public Optional<String> fetch(AssistantRequestContext context) {
            Dashboard d = exitService.dashboard();
            if (d == null) return Optional.empty();
            return Optional.of(("Active exit cases: %d - %d pending manager approval (%d of them escalated), "
                    + "%d under discussion, %d pending HR approval, %d approved and serving notice or clearing. "
                    + "Withdrawal requests awaiting a decision: %d.").formatted(
                    d.active(), d.pendingManager(), d.escalated(), d.underDiscussion(), d.pendingHr(), d.serving(),
                    d.withdrawalRequests()));
        }
    }

    private static String summary(ExitCaseDto c) {
        StringBuilder out = new StringBuilder(status(c.status()));
        if (c.resignationDate() != null) out.append(", dated ").append(c.resignationDate());
        if (c.finalLwd() != null) {
            out.append(", last working day ").append(LiveDataText.relative(c.finalLwd(), LocalDate.now()));
        } else {
            LocalDate expected = c.managerLwd() != null ? c.managerLwd()
                    : c.requestedLwd() != null ? c.requestedLwd() : c.calculatedLwd();
            if (expected != null) out.append(", expected last working day ").append(expected).append(" (not yet confirmed by HR)");
        }
        if (ExitCase.WD_PENDING_MANAGER.equals(c.withdrawalStatus())) out.append(", withdrawal awaiting manager approval");
        if (ExitCase.WD_PENDING_HR.equals(c.withdrawalStatus())) out.append(", withdrawal awaiting HR approval");
        if (c.clearanceTotal() > 0) {
            out.append(", clearance ").append(c.clearanceCleared()).append(" of ").append(c.clearanceTotal()).append(" cleared");
        }
        return out.toString();
    }

    /** The labels the Exit page shows (frontend pages/exit/shared.tsx STATUS_LABEL). */
    private static String status(String status) {
        if (status == null) return "Unknown status";
        return switch (status) {
            case ExitCase.PENDING_MANAGER -> "Pending Manager Approval";
            case ExitCase.UNDER_DISCUSSION -> "Under Discussion";
            case ExitCase.PENDING_HR -> "Pending HR Approval";
            case ExitCase.APPROVED -> "Approved";
            case ExitCase.CLEARANCE_COMPLETED -> "Clearance Completed";
            case ExitCase.REJECTED -> "Rejected";
            case ExitCase.WITHDRAWN -> "Withdrawn";
            case ExitCase.COMPLETED -> "Completed";
            default -> status;
        };
    }
}
