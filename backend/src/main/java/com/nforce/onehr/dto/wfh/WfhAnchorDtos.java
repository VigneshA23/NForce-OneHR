package com.nforce.onehr.dto.wfh;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/** WFH-05: anchor day rules and the weekly hybrid roster. */
public final class WfhAnchorDtos {

    private WfhAnchorDtos() {}

    /** One anchor rule. {@code days} are day names such as TUESDAY. */
    public record Rule(UUID id, String scopeType, UUID scopeId, String scopeName, List<String> days, int memberCount,
                       LocalDateTime updatedAt) {}

    public record SaveRule(@NotBlank String scopeType, @NotNull UUID scopeId, @NotEmpty List<String> days) {}

    /** Something a rule can be set for. */
    public record ScopeOption(UUID id, String name, int memberCount) {}

    public record Scopes(List<ScopeOption> teams, List<ScopeOption> departments, List<ScopeOption> locations,
                         boolean canSetOrgWide) {}

    /** The caller's own anchor days. {@code exempt} is true for REMOTE employees. */
    public record Mine(String workMode, boolean exempt, List<String> days, String scopeType, String scopeName) {}

    /** One day of the weekly roster. {@code anchor} is true when any listed member is expected in the office. */
    public record RosterDay(LocalDate date, String dayName, boolean anchor) {}

    /**
     * One member on one day. {@code status}: OFFICE, WFH, WFH_PENDING, LEAVE, OFF (week off or holiday) or REMOTE
     * (a REMOTE work-mode employee). {@code anchor}: the day is an office day for this member.
     */
    public record Cell(LocalDate date, String status, boolean anchor, BigDecimal fraction) {}

    public record Member(UUID userId, String name, String code, String workMode, List<Cell> cells) {}

    /** Headcount planned for a day: people in the office, working from home, away, and remote. */
    public record Occupancy(LocalDate date, BigDecimal office, BigDecimal wfh, int leave, int off, int remote, int total) {}

    public record Roster(LocalDate weekStart, LocalDate weekEnd, String scopeType, UUID scopeId, String scopeName,
                         List<String> anchorDays, List<RosterDay> days, List<Member> members, List<Occupancy> occupancy) {}
}
