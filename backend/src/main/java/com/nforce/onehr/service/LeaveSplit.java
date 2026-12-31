package com.nforce.onehr.service;

import com.nforce.onehr.dto.CreateLeaveRequestRequest;
import com.nforce.onehr.entity.LeaveHalfDaySession;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * Not enough balance: where a request can be cut into two separate requests, the first for the days the balance
 * still covers and the second for the rest (Unpaid Leave or another type the employee picks). The first part takes
 * the earliest days; a cut falls after a whole working date or after its first half. The second part starts at the
 * second half of the cut date, or on the next working date (never on a week-off or holiday). Pure: the caller counts
 * each first part and keeps the last cut its balance covers.
 */
public final class LeaveSplit {

    private LeaveSplit() {}

    /** One way to cut: the first and second request. */
    public record Cut(CreateLeaveRequestRequest first, CreateLeaveRequestRequest second) {}

    /**
     * Every cut of {@code req}, earliest first. {@code workingDates}: the request's counted working dates, in order;
     * {@code halfDays}: whether a cut may fall at midday. None for a single-date half day, quarter day or hours.
     */
    public static List<Cut> cuts(CreateLeaveRequestRequest req, List<LocalDate> workingDates, boolean halfDays) {
        List<Cut> out = new ArrayList<>();
        if (req.isHalfDay() || req.isQuarterDay() || req.getHours() != null) return out;
        LocalDate start = req.getStartDate();
        LocalDate end = req.getEndDate();
        boolean startHalf = end.isAfter(start) && LeaveHalfDaySession.SECOND_HALF.equals(req.getStartSession());
        boolean endHalf = end.isAfter(start) && LeaveHalfDaySession.FIRST_HALF.equals(req.getEndSession());
        for (int i = 0; i < workingDates.size(); i++) {
            LocalDate d = workingDates.get(i);
            // Half of d: only where the request takes all of d.
            if (halfDays && !(startHalf && d.equals(start)) && !(endHalf && d.equals(end))) {
                out.add(new Cut(part(req, start, d, startHalf, true), part(req, d, end, true, endHalf)));
            }
            // All of d, the rest from the next working date.
            if (i + 1 < workingDates.size()) {
                out.add(new Cut(part(req, start, d, startHalf, false), part(req, workingDates.get(i + 1), end, false, endHalf)));
            }
        }
        return out;
    }

    /** [from, to], starting at midday and/or ending at midday; a single date becomes a full or half day. */
    static CreateLeaveRequestRequest part(CreateLeaveRequestRequest template, LocalDate from, LocalDate to,
                                          boolean startsSecondHalf, boolean endsFirstHalf) {
        CreateLeaveRequestRequest p = copy(template);
        p.setStartDate(from);
        p.setEndDate(to);
        p.setStartSession(null);
        p.setEndSession(null);
        p.setHalfDay(false);
        p.setHalfDaySession(null);
        if (from.equals(to)) {
            if (startsSecondHalf || endsFirstHalf) {
                p.setHalfDay(true);
                p.setHalfDaySession(startsSecondHalf ? LeaveHalfDaySession.SECOND_HALF : LeaveHalfDaySession.FIRST_HALF);
            }
        } else {
            if (startsSecondHalf) p.setStartSession(LeaveHalfDaySession.SECOND_HALF);
            if (endsFirstHalf) p.setEndSession(LeaveHalfDaySession.FIRST_HALF);
        }
        return p;
    }

    static CreateLeaveRequestRequest copy(CreateLeaveRequestRequest r) {
        CreateLeaveRequestRequest c = new CreateLeaveRequestRequest();
        c.setLeaveTypeCode(r.getLeaveTypeCode());
        c.setStartDate(r.getStartDate());
        c.setEndDate(r.getEndDate());
        c.setHalfDay(r.isHalfDay());
        c.setHalfDaySession(r.getHalfDaySession());
        c.setStartSession(r.getStartSession());
        c.setEndSession(r.getEndSession());
        c.setHours(r.getHours());
        c.setQuarterDay(r.isQuarterDay());
        c.setReason(r.getReason());
        return c;
    }
}
