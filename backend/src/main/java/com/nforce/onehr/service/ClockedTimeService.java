package com.nforce.onehr.service;

import com.nforce.onehr.entity.Attendance;
import com.nforce.onehr.entity.AttendancePunch;
import com.nforce.onehr.entity.ShiftVersion;
import com.nforce.onehr.repository.AttendancePunchRepository;
import com.nforce.onehr.repository.WebClockInRequestRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * How much of a working day was clocked before and after the shift's own end. An attendance row's
 * workedMinutes stops at shift end on purpose (a forgotten check-out must not inflate the day), so
 * overtime and weekday Comp-Off cannot be read from it: this goes back to the real sessions.
 */
@Service
@RequiredArgsConstructor
public class ClockedTimeService {

    private static final String SOURCE_REGULARIZATION = "REGULARIZATION";

    private final AttendancePunchRepository punchRepository;
    private final WebClockInRequestRepository webClockInRepository;

    /** One closed in/out pair, from the normal check-in or the web clock-in. */
    record Session(LocalDateTime start, LocalDateTime end) {}

    /** Minutes clocked up to the shift end, and minutes clocked after it. */
    public record ClockedTime(int beforeShiftEnd, int afterShiftEnd) {
        public int total() {
            return beforeShiftEnd + afterShiftEnd;
        }

        /**
         * Extra time on a working day: everything clocked after the shift ended, plus any time before the
         * shift end beyond the scheduled hours (someone who started early).
         */
        public int extraMinutes(int scheduledMinutes) {
            return Math.max(0, beforeShiftEnd - scheduledMinutes) + afterShiftEnd;
        }
    }

    /** The closed sessions of these attendance rows, keyed by attendance id. Two queries whatever the number of rows. */
    @Transactional(readOnly = true)
    public Map<UUID, List<Session>> closedSessions(Collection<Attendance> records, LocalDate from, LocalDate to) {
        Map<UUID, List<Session>> byRecord = new HashMap<>();
        if (records.isEmpty()) return byRecord;
        Map<String, UUID> recordByDay = new HashMap<>();
        Set<UUID> employeeIds = new HashSet<>();
        for (Attendance a : records) {
            recordByDay.put(a.getEmployeeUserId() + "|" + a.getWorkDate(), a.getId());
            employeeIds.add(a.getEmployeeUserId());
        }

        Map<UUID, List<AttendancePunch>> punches = new HashMap<>();
        for (AttendancePunch p : punchRepository.findForEmployeesBetween(employeeIds, from, to)) {
            punches.computeIfAbsent(p.getAttendanceRecordId(), k -> new ArrayList<>()).add(p);
        }
        punches.forEach((recordId, list) -> {
            for (int i = 0; i < list.size(); i++) {
                AttendancePunch p = list.get(i);
                // A session closed at the very instant the next one opened was closed by the system
                // (AttendanceService.openPunch), not by the employee: its end is not a real clock-out.
                boolean closedBySystem = i + 1 < list.size() && p.getCheckOutAt() != null
                        && p.getCheckOutAt().equals(list.get(i + 1).getCheckInAt());
                if (!closedBySystem) add(byRecord, recordId, p.getCheckInAt(), p.getCheckOutAt());
            }
        });
        webClockInRepository.findByEmployeeUserIdInAndWorkDateBetween(employeeIds, from, to).forEach(w ->
                add(byRecord, recordByDay.get(w.getEmployeeUserId() + "|" + w.getWorkDate()), w.getRequestedCheckIn(), w.getCheckedOutAt()));
        return byRecord;
    }

    private static void add(Map<UUID, List<Session>> byRecord, UUID recordId, LocalDateTime start, LocalDateTime end) {
        // An open session has no end yet, and one auto-closed at a shift end it started after ends before it began.
        if (recordId == null || start == null || end == null || !end.isAfter(start)) return;
        byRecord.computeIfAbsent(recordId, k -> new ArrayList<>()).add(new Session(start, end));
    }

    /**
     * Splits the day at the shift end. A regularized day counts from its corrected check-in to its corrected
     * check-out; any other day adds up its sessions, so breaks count for neither side and overlapping normal
     * and web sessions count once.
     *
     * @param record   a row with a check-in and a check-out
     * @param sessions the row's closed sessions, null or empty when none were kept
     */
    static ClockedTime split(Attendance record, List<Session> sessions, ShiftVersion shift) {
        LocalDateTime shiftEnd = shiftEndAt(record.getWorkDate(), shift);
        if (SOURCE_REGULARIZATION.equals(record.getSource()) || sessions == null || sessions.isEmpty()) {
            Session day = new Session(record.getCheckInAt(), record.getCheckOutAt());
            int before = minutesBefore(day, shiftEnd);
            before -= unpaidBreak(before, 0, shift);
            // Rows kept without their sessions can hold a break in the stored total; never count more than it.
            if (record.getWorkedMinutes() != null && record.getWorkedMinutes() > 0) before = Math.min(before, record.getWorkedMinutes());
            return new ClockedTime(before, minutesAfter(day, shiftEnd));
        }
        int before = 0;
        int after = 0;
        long gaps = 0;
        LocalDateTime previousEnd = null;
        for (Session s : merge(sessions)) {
            before += minutesBefore(s, shiftEnd);
            after += minutesAfter(s, shiftEnd);
            if (previousEnd != null) gaps += Duration.between(previousEnd, s.start()).toMinutes();
            previousEnd = s.end();
        }
        before -= unpaidBreak(before, gaps, shift);
        return new ClockedTime(before, after);
    }

    private static int unpaidBreak(int workedMinutes, long gapMinutes, ShiftVersion shift) {
        int brk = shift.getBreakMinutes() != null ? shift.getBreakMinutes() : 0;
        return ExpectedWorkHoursService.unpaidBreak(workedMinutes, gapMinutes, brk, OtCalculationService.scheduledMinutes(shift));
    }

    /** The shift's end on a work date; an end at or before the start falls on the next day. */
    static LocalDateTime shiftEndAt(LocalDate workDate, ShiftVersion shift) {
        boolean overnight = !shift.getEndTime().isAfter(shift.getStartTime());
        return (overnight ? workDate.plusDays(1) : workDate).atTime(shift.getEndTime());
    }

    private static List<Session> merge(List<Session> sessions) {
        List<Session> sorted = new ArrayList<>(sessions);
        sorted.sort(Comparator.comparing(Session::start));
        List<Session> merged = new ArrayList<>();
        for (Session s : sorted) {
            Session last = merged.isEmpty() ? null : merged.get(merged.size() - 1);
            if (last == null || s.start().isAfter(last.end())) {
                merged.add(s);
            } else if (s.end().isAfter(last.end())) {
                merged.set(merged.size() - 1, new Session(last.start(), s.end()));
            }
        }
        return merged;
    }

    private static int minutesBefore(Session s, LocalDateTime cut) {
        LocalDateTime end = s.end().isBefore(cut) ? s.end() : cut;
        return end.isAfter(s.start()) ? (int) Duration.between(s.start(), end).toMinutes() : 0;
    }

    private static int minutesAfter(Session s, LocalDateTime cut) {
        LocalDateTime start = s.start().isAfter(cut) ? s.start() : cut;
        return s.end().isAfter(start) ? (int) Duration.between(start, s.end()).toMinutes() : 0;
    }
}
