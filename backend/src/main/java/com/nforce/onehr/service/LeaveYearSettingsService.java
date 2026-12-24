package com.nforce.onehr.service;

import com.nforce.onehr.config.AttendanceProperties;
import com.nforce.onehr.entity.LeaveSettings;
import com.nforce.onehr.entity.LeaveYearChange;
import com.nforce.onehr.repository.LeaveBalanceRepository;
import com.nforce.onehr.repository.LeaveSettingsRepository;
import com.nforce.onehr.repository.LeaveYearChangeRepository;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.Month;
import java.time.ZoneId;
import java.time.format.TextStyle;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * YE-06: the leave-year start month setting, plus the leave-year changes applied since ({@link LeaveYearChangeService}).
 * Both are loaded into {@link LeaveYear} at startup and refreshed every minute (so every instance follows a change).
 * Saving a new start month directly is only allowed while no balance exists for the current or a later leave year and no
 * change was ever applied; otherwise the start month is changed by stretching or shrinking one leave year
 * ({@link LeaveYearChangeService}).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class LeaveYearSettingsService {

    static final short ROW_ID = 1;
    static final String AUDIT_ACTION = "LEAVE_YEAR_START_MONTH_CHANGED";

    private final LeaveSettingsRepository settingsRepository;
    private final LeaveBalanceRepository balanceRepository;
    private final LeaveYearChangeRepository changeRepository;
    private final AuditService auditService;
    private final AttendanceProperties attendanceProperties;

    /** One leave year: its id (start year), label, dates and length in months. */
    public record YearInfo(int year, String label, LocalDate start, LocalDate end, int months) {
        static YearInfo of(int year) {
            return new YearInfo(year, LeaveYear.label(year), LeaveYear.start(year), LeaveYear.end(year), LeaveYear.monthsIn(year));
        }
    }

    /** From leave year {@code fromYear} on, leave years start in {@code startMonth} (for the frontend's own leave-year maths). */
    public record ChangeRule(int fromYear, int startMonth) {}

    /**
     * What the apply form and balance pages need: the start month, the current leave year, the years whose balances can
     * be viewed today (the next one from the last two months of the current one), and the rules the leave years follow
     * ({@code baseMonth} before the first change, then each change).
     */
    public record LeaveYearView(int startMonth, String startMonthName, YearInfo current, List<YearInfo> viewable,
                                int baseMonth, List<ChangeRule> changes) {}

    /**
     * The settings page: the view, whether the start month can be saved directly ({@code locked} false) or why not, and
     * the leave year after the current one (to show a waiting change).
     */
    public record LeaveYearSettings(int startMonth, String startMonthName, YearInfo current, boolean locked, String lockReason,
                                    YearInfo next) {}

    @PostConstruct
    void load() {
        try {
            refresh();
        } catch (Exception e) {
            // e.g. a test database without the tables: keep the default (January).
            log.warn("Leave year settings could not be loaded; using a January start: {}", e.getMessage());
        }
    }

    /** Picks up a change made on another instance. */
    @Scheduled(fixedDelayString = "${app.leave.year-settings.refresh-ms:60000}", initialDelayString = "${app.leave.year-settings.refresh-ms:60000}")
    public void refresh() {
        LeaveYear.setCalendar(loadCalendar());
    }

    /** The leave years as stored: the configured start month and the changes in force. */
    @Transactional(readOnly = true)
    public LeaveYearCalendar loadCalendar() {
        int base = settingsRepository.findById(ROW_ID).map(LeaveSettings::getLeaveYearStartMonth).orElse(1);
        List<LeaveYearCalendar.Change> changes = changeRepository.findByStatusOrderByFromYearAsc(LeaveYearChange.APPLIED).stream()
                .map(c -> new LeaveYearCalendar.Change(c.getFromYear(), c.getStartMonth())).toList();
        return new LeaveYearCalendar(base, changes);
    }

    LocalDate today() {
        return LocalDate.now(ZoneId.of(attendanceProperties.getZone()));
    }

    public LeaveYearView view() {
        LocalDate today = today();
        List<YearInfo> years = new ArrayList<>();
        for (int y : LeaveYear.viewable(today)) years.add(YearInfo.of(y));
        LeaveYearCalendar cal = LeaveYear.calendar();
        int m = cal.latestMonth();
        return new LeaveYearView(m, monthName(m), YearInfo.of(LeaveYear.of(today)), years, cal.baseMonth(),
                cal.changes().stream().map(c -> new ChangeRule(c.fromYear(), c.startMonth())).toList());
    }

    @Transactional(readOnly = true)
    public LeaveYearSettings settings() {
        int m = LeaveYear.startMonth();
        String reason = lockReason();
        int current = LeaveYear.of(today());
        return new LeaveYearSettings(m, monthName(m), YearInfo.of(current), reason != null, reason, YearInfo.of(current + 1));
    }

    /** Null when the start month may be saved directly; otherwise why it is changed with a guided leave-year change. */
    String lockReason() {
        int current = LeaveYear.of(today());
        if (!changeRepository.findByStatusOrderByFromYearAsc(LeaveYearChange.APPLIED).isEmpty()) {
            return "The leave year was changed before, so a new start month is set with \"Change leave year\": one leave year "
                    + "is stretched or shrunk to meet it.";
        }
        if (!balanceRepository.existsByYearGreaterThanEqual(current)) return null;
        return "Leave balances already exist for the " + LeaveYear.label(current) + " leave year, so a new start month is set "
                + "with \"Change leave year\": one leave year is stretched or shrunk to meet it, and balances, approved leave "
                + "and credits move with it.";
    }

    /** Saves the start month directly — only before any balance or change exists (see {@link #lockReason}). */
    @Transactional
    public LeaveYearSettings update(int startMonth, UUID actorId) {
        if (startMonth < 1 || startMonth > 12) throw new IllegalArgumentException("Choose a month from January to December.");
        LeaveSettings s = settingsRepository.lockById(ROW_ID)
                .orElseGet(() -> LeaveSettings.builder().id(ROW_ID).leaveYearStartMonth(1).build());
        int before = s.getLeaveYearStartMonth();
        if (before != startMonth) {
            String reason = lockReason();
            if (reason != null) throw new IllegalStateException(reason);
            s.setLeaveYearStartMonth(startMonth);
            s.setUpdatedBy(actorId);
            s.setUpdatedAt(LocalDateTime.now());
            settingsRepository.save(s);
            LeaveYear.setStartMonth(startMonth);
            auditService.log(actorId, AUDIT_ACTION, null, "{\"leaveYearStartMonth\":" + before + "}",
                    "{\"leaveYearStartMonth\":" + startMonth + "}");
        }
        return settings();
    }

    static String monthName(int m) {
        return Month.of(m).getDisplayName(TextStyle.FULL, Locale.ENGLISH);
    }
}
