package com.nforce.onehr.service;

import com.nforce.onehr.dto.CreateLeaveRequestRequest;
import com.nforce.onehr.entity.LeaveDurationType;
import com.nforce.onehr.entity.LeaveHalfDaySession;
import com.nforce.onehr.entity.LeaveRequest;

import java.time.LocalDate;
import java.util.Collection;
import java.util.EnumSet;
import java.util.Set;

/**
 * Whether two leave requests of one employee clash. They clash when they share a date, unless on every shared date
 * one takes the first half and the other the second half (e.g. Paid Leave on the morning of 11 Dec and Unpaid Leave
 * from that afternoon, as raised when the balance runs out). Hourly and quarter-day leave hold no particular half,
 * so they count as the whole date.
 */
public final class LeaveOverlap {

    private LeaveOverlap() {}

    /** The part of a date a request takes. */
    public enum Part { FULL, FIRST_HALF, SECOND_HALF }

    /**
     * A request's dates and half-day edges. {@code singleHalf}: the session of a single-date half day;
     * {@code startsSecondHalf}/{@code endsFirstHalf}: a range's half first / last date; {@code partial}: hourly or quarter day.
     */
    public record Span(LocalDate start, LocalDate end, String singleHalf, boolean startsSecondHalf, boolean endsFirstHalf,
                       boolean partial) {

        public static Span of(LeaveRequest r) {
            boolean partial = LeaveDurationType.HOURLY.equals(r.getDurationType())
                    || LeaveDurationType.QUARTER_DAY.equals(r.getDurationType());
            return new Span(r.getStartDate(), r.getEndDate(), r.isHalfDay() ? r.getHalfDaySession() : null,
                    LeaveHalfDaySession.SECOND_HALF.equals(r.getStartSession()),
                    LeaveHalfDaySession.FIRST_HALF.equals(r.getEndSession()), partial);
        }

        /**
         * The dates [from, to] of {@code r} (e.g. its cancelled days): a half day of {@code r} only stays half on its own
         * first / last date; anything else is the whole date (never less than {@code r} took).
         */
        public static Span of(LeaveRequest r, LocalDate from, LocalDate to) {
            Span whole = of(r);
            return new Span(from, to, whole.singleHalf(), whole.startsSecondHalf() && from.equals(r.getStartDate()),
                    whole.endsFirstHalf() && to.equals(r.getEndDate()), whole.partial());
        }

        public static Span of(CreateLeaveRequestRequest req) {
            boolean range = req.getEndDate() != null && req.getStartDate() != null && req.getEndDate().isAfter(req.getStartDate());
            return new Span(req.getStartDate(), req.getEndDate(), req.isHalfDay() ? req.getHalfDaySession() : null,
                    range && LeaveHalfDaySession.SECOND_HALF.equals(req.getStartSession()),
                    range && LeaveHalfDaySession.FIRST_HALF.equals(req.getEndSession()),
                    req.getHours() != null || req.isQuarterDay());
        }

        /** The part of {@code date} this request takes (callers ask only for dates inside the request). */
        public Part on(LocalDate date) {
            if (partial) return Part.FULL;
            if (singleHalf != null) return half(singleHalf);
            if (startsSecondHalf && date.equals(start)) return Part.SECOND_HALF;
            if (endsFirstHalf && date.equals(end)) return Part.FIRST_HALF;
            return Part.FULL;
        }

        private static Part half(String session) {
            if (LeaveHalfDaySession.FIRST_HALF.equals(session)) return Part.FIRST_HALF;
            if (LeaveHalfDaySession.SECOND_HALF.equals(session)) return Part.SECOND_HALF;
            return Part.FULL; // a legacy half day without a session: the whole date
        }
    }

    /** Whether the two requests take the same part of any date. */
    public static boolean conflicts(Span a, Span b) {
        LocalDate from = a.start().isAfter(b.start()) ? a.start() : b.start();
        LocalDate to = a.end().isBefore(b.end()) ? a.end() : b.end();
        for (LocalDate d = from; !d.isAfter(to); d = d.plusDays(1)) {
            Part pa = a.on(d);
            Part pb = b.on(d);
            if (pa == Part.FULL || pb == Part.FULL || pa == pb) return true;
        }
        return false;
    }

    /** Whether {@code candidate} clashes with any of {@code existing}. */
    public static boolean conflictsWithAny(Span candidate, Collection<LeaveRequest> existing) {
        return existing.stream().anyMatch(r -> conflicts(Span.of(r), candidate));
    }

    /**
     * Whether the requests' parts of {@code date} add up to less than the whole date (only a half is on leave). Two
     * opposite halves make a whole date.
     */
    public static boolean onlyHalfOn(Collection<LeaveRequest> requests, LocalDate date) {
        Set<Part> parts = EnumSet.noneOf(Part.class);
        for (LeaveRequest r : requests) {
            if (r.getStartDate().isAfter(date) || r.getEndDate().isBefore(date)) continue;
            // isHalfOn is the attendance view: hourly/quarter-day leave there is "not a half day", i.e. the whole date.
            // A half day saved without its session (legacy) is some half: counted as the first.
            Part part = r.isHalfOn(date) ? Span.of(r).on(date) : Part.FULL;
            parts.add(part == Part.FULL && r.isHalfOn(date) ? Part.FIRST_HALF : part);
        }
        if (parts.isEmpty() || parts.contains(Part.FULL)) return false;
        return !(parts.contains(Part.FIRST_HALF) && parts.contains(Part.SECOND_HALF));
    }
}
