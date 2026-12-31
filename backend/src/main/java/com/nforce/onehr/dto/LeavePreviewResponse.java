package com.nforce.onehr.dto;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * LV-07: what an unsaved leave request would take, for the apply form. {@code days}: each date looked at with
 * its kind (WORKING, SANDWICHED, WEEKLY_OFF, HOLIDAY — the last two not counted) and a note (holiday name).
 * {@code problem}: the first reason it would be refused (dates, a plan rule or the balance), else null; when the
 * dates themselves can't be counted, only {@code problem} is set. {@code split}: when the only problem is that the
 * type's balance is short, the two separate requests the system can raise instead (null otherwise).
 */
public record LeavePreviewResponse(BigDecimal totalDays, BigDecimal workingDays, BigDecimal sandwichedDays, String summary,
                                   Map<Integer, BigDecimal> daysByYear, List<Day> days, String problem, Split split) {

    public record Day(LocalDate date, String kind, BigDecimal days, String note) {}

    /**
     * Not enough balance: the first request ({@code first}, of the type applied for) takes what the balance covers,
     * the second ({@code second}, dates only) the rest, as any of {@code options} (Unpaid Leave first). An option with
     * a {@code problem} can't take the rest. {@code first.problem}: why even the first request would be refused.
     */
    public record Split(String leaveTypeCode, String leaveTypeName, Part first, Part second, List<Option> options) {}

    /** One of the two requests: its dates, half days and (first request, or per option) day count. */
    public record Part(LocalDate startDate, LocalDate endDate, boolean halfDay, String halfDaySession, String startSession,
                       String endSession, BigDecimal days, String problem) {}

    /** A leave type the second request can be: its day count for those dates, and why it can't be used (else null). */
    public record Option(String leaveTypeCode, String leaveTypeName, String classification, BigDecimal days, String problem) {}

    public LeavePreviewResponse(BigDecimal totalDays, BigDecimal workingDays, BigDecimal sandwichedDays, String summary,
                                Map<Integer, BigDecimal> daysByYear, List<Day> days, String problem) {
        this(totalDays, workingDays, sandwichedDays, summary, daysByYear, days, problem, null);
    }

    public static LeavePreviewResponse refused(String problem) {
        return new LeavePreviewResponse(null, null, null, null, Map.of(), List.of(), problem, null);
    }
}
