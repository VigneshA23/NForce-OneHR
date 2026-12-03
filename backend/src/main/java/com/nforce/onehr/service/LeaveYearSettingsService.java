package com.nforce.onehr.service;

import com.nforce.onehr.config.AttendanceProperties;
import com.nforce.onehr.entity.LeaveSettings;
import com.nforce.onehr.repository.LeaveBalanceRepository;
import com.nforce.onehr.repository.LeaveSettingsRepository;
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
 * YE-06: the leave-year start month setting. Loaded into {@link LeaveYear} at startup and refreshed every few minutes
 * (so every instance follows a change); changing it is refused while balances exist for the current or a later leave
 * year, since those balances were opened, credited and carried forward under the old year (a guided conversion is
 * LV-05's job).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class LeaveYearSettingsService {

    static final short ROW_ID = 1;
    static final String AUDIT_ACTION = "LEAVE_YEAR_START_MONTH_CHANGED";

    private final LeaveSettingsRepository settingsRepository;
    private final LeaveBalanceRepository balanceRepository;
    private final AuditService auditService;
    private final AttendanceProperties attendanceProperties;

    /** One leave year: its id (start year), label and dates. */
    public record YearInfo(int year, String label, LocalDate start, LocalDate end) {
        static YearInfo of(int year) {
            return new YearInfo(year, LeaveYear.label(year), LeaveYear.start(year), LeaveYear.end(year));
        }
    }

    /**
     * What the apply form and balance pages need: the start month, the current leave year and the years whose balances
     * can be viewed today (the next one from the last two months of the current one).
     */
    public record LeaveYearView(int startMonth, String startMonthName, YearInfo current, List<YearInfo> viewable) {}

    /** The settings page: the view, plus whether the start month can be changed now and why not. */
    public record LeaveYearSettings(int startMonth, String startMonthName, YearInfo current, boolean locked, String lockReason) {}

    @PostConstruct
    void load() {
        try {
            refresh();
        } catch (Exception e) {
            // e.g. a test database without the table: keep the default (January).
            log.warn("Leave year settings could not be loaded; using a January start: {}", e.getMessage());
        }
    }

    /** Picks up a change made on another instance. */
    @Scheduled(fixedDelayString = "${app.leave.year-settings.refresh-ms:300000}", initialDelayString = "${app.leave.year-settings.refresh-ms:300000}")
    public void refresh() {
        settingsRepository.findById(ROW_ID).ifPresent(s -> LeaveYear.setStartMonth(s.getLeaveYearStartMonth()));
    }

    LocalDate today() {
        return LocalDate.now(ZoneId.of(attendanceProperties.getZone()));
    }

    public LeaveYearView view() {
        LocalDate today = today();
        List<YearInfo> years = new ArrayList<>();
        for (int y : LeaveYear.viewable(today)) years.add(YearInfo.of(y));
        int m = LeaveYear.startMonth();
        return new LeaveYearView(m, monthName(m), YearInfo.of(LeaveYear.of(today)), years);
    }

    @Transactional(readOnly = true)
    public LeaveYearSettings settings() {
        int m = LeaveYear.startMonth();
        String reason = lockReason();
        return new LeaveYearSettings(m, monthName(m), YearInfo.of(LeaveYear.of(today())), reason != null, reason);
    }

    /** Null when the start month may be changed; otherwise why not. */
    String lockReason() {
        int current = LeaveYear.of(today());
        if (!balanceRepository.existsByYearGreaterThanEqual(current)) return null;
        return "Leave balances already exist for the " + LeaveYear.label(current) + " leave year, so the start month can't be "
                + "changed now: those balances were credited and carried forward under the current leave year. Changing it "
                + "needs a guided conversion of the balances.";
    }

    @Transactional
    public LeaveYearSettings update(int startMonth, UUID actorId) {
        if (startMonth < 1 || startMonth > 12) throw new IllegalArgumentException("Choose a month from January to December.");
        LeaveSettings s = settingsRepository.findById(ROW_ID)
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
