package com.nforce.onehr.service;

import com.nforce.onehr.dto.probation.ProbationDtos.*;
import com.nforce.onehr.entity.Employee;
import com.nforce.onehr.entity.EmployeeManagerHistory;
import com.nforce.onehr.entity.ProbationEvent;
import com.nforce.onehr.entity.ProbationSettings;
import com.nforce.onehr.entity.User;
import com.nforce.onehr.repository.EmployeeManagerHistoryRepository;
import com.nforce.onehr.repository.EmployeeRepository;
import com.nforce.onehr.repository.ProbationEventRepository;
import com.nforce.onehr.repository.ProbationSettingsRepository;
import com.nforce.onehr.repository.UserRepository;
import com.nforce.onehr.security.EffectivePermissionService;
import com.nforce.onehr.service.assignment.EmployeeAttributesChangedEvent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.*;

/**
 * Probation management. An employee's probation lives on two existing Employee columns —
 * {@code probationEndDate} (last day of probation) and {@code confirmationDate} (first day as a
 * confirmed employee) — which leave eligibility (LV-06) and exit notice periods already read. This
 * service is the only writer of both: the default on creation (from {@link ProbationSettings}),
 * HR's revise / extend / confirm actions, the daily reminder and auto-confirm job, and the
 * re-derivation when a joining date changes. Every change is audited and kept in probation_events.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class ProbationService {

    /** Status as of a given day. ON_PROBATION / EXTENDED / OVERDUE are "not confirmed yet". */
    public enum Status { NOT_APPLICABLE, ON_PROBATION, EXTENDED, OVERDUE, CONFIRMED }

    public static final String HR_MODULE = "employees";
    private static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("d MMM yyyy");
    /** "Ending soon" on the HR list = ends within this many days. */
    public static final int ENDING_SOON_DAYS = 30;

    private final ProbationSettingsRepository settingsRepository;
    private final ProbationEventRepository eventRepository;
    private final EmployeeRepository employeeRepository;
    private final EmployeeManagerHistoryRepository historyRepository;
    private final UserRepository userRepository;
    private final EffectivePermissionService permissionService;
    private final NotificationService notificationService;
    private final AuditService auditService;
    private final AuditSnapshotSerializer auditSnapshot;
    private final ApplicationEventPublisher eventPublisher;

    // ── Status ────────────────────────────────────────────────────────────────

    /** Same reading of the two dates as LeaveEmployeeProfile#onProbation and ExitService#isProbation. */
    public static Status status(Employee e, LocalDate today) {
        LocalDate confirmed = e.getConfirmationDate();
        LocalDate end = e.getProbationEndDate();
        if (confirmed != null && !confirmed.isAfter(today)) return Status.CONFIRMED;
        if (end == null) return confirmed != null ? Status.ON_PROBATION : Status.NOT_APPLICABLE;
        if (today.isAfter(end)) return confirmed != null ? Status.ON_PROBATION : Status.OVERDUE;
        return e.getProbationExtensionCount() > 0 ? Status.EXTENDED : Status.ON_PROBATION;
    }

    // ── Settings ──────────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public SettingsDto settings() {
        return toDto(loadSettings());
    }

    @Transactional
    public SettingsDto updateSettings(UpdateSettingsRequest req, String actorEmail) {
        User actor = actor(actorEmail);
        ProbationSettings s = loadSettings();
        String before = auditSnapshot.toJson(settingsMap(s));
        s.setEnabled(req.enabled());
        s.setDefaultMonths(req.defaultMonths());
        s.setFullTimeMonths(req.fullTimeMonths());
        s.setPartTimeMonths(req.partTimeMonths());
        s.setContractMonths(req.contractMonths());
        s.setInternMonths(req.internMonths());
        s.setReminderDaysBefore(req.reminderDaysBefore());
        s.setMaxExtensions(req.maxExtensions());
        s.setAutoConfirm(req.autoConfirm());
        s.setUpdatedBy(actor.getId());
        s.setUpdatedAt(LocalDateTime.now());
        settingsRepository.save(s);
        auditService.log(actor.getId(), "PROBATION_SETTINGS_UPDATED", null, before, auditSnapshot.toJson(settingsMap(s)));
        return toDto(s);
    }

    ProbationSettings loadSettings() {
        return settingsRepository.findById(ProbationSettings.SINGLETON_ID)
                .orElseGet(() -> settingsRepository.save(ProbationSettings.builder().build()));
    }

    /** Policy default: the day before joining + N months (6 months from 1 Jan ends 30 Jun); null = no probation. */
    public static LocalDate defaultEndDate(ProbationSettings s, LocalDate joiningDate, String employmentType) {
        if (!s.isEnabled() || joiningDate == null) return null;
        int months = s.monthsFor(employmentType);
        return months <= 0 ? null : joiningDate.plusMonths(months).minusDays(1);
    }

    @Transactional(readOnly = true)
    public DefaultEndDate defaultFor(LocalDate joiningDate, String employmentType) {
        ProbationSettings s = loadSettings();
        return new DefaultEndDate(defaultEndDate(s, joiningDate, employmentType),
                s.isEnabled() ? s.monthsFor(employmentType) : 0, s.isEnabled());
    }

    // ── Hooks from employee creation / joining-date change ───────────────────

    /**
     * Sets the probation end date of a just-built employee (not saved yet): {@code noProbation} =
     * none; an explicit date = that date (on or after joining); otherwise the policy default.
     */
    public void applyOnCreate(Employee emp, LocalDate explicitEndDate, Boolean noProbation) {
        LocalDate end;
        if (Boolean.TRUE.equals(noProbation)) {
            end = null;
        } else if (explicitEndDate != null) {
            requireOnOrAfterJoining(emp, explicitEndDate, "Probation end date");
            end = explicitEndDate;
        } else {
            end = defaultEndDate(loadSettings(), emp.getJoiningDate(), emp.getEmploymentType());
        }
        emp.setProbationEndDate(end);
    }

    /** After the employee row exists: records the starting point in the probation history. */
    public void recordCreated(Employee emp, UUID actorId) {
        if (emp.getProbationEndDate() == null) return;
        event(emp.getUserId(), ProbationEvent.SET, null, emp.getProbationEndDate(), null, "Set at onboarding", actorId);
    }

    /**
     * Joining date changed: a probation that still follows the policy default for the old joining
     * date (never extended, not confirmed) moves with it. A hand-set or extended date is left alone.
     */
    public void onJoiningDateChanged(Employee emp, LocalDate oldJoiningDate, UUID actorId) {
        if (emp.getConfirmationDate() != null || emp.getProbationExtensionCount() > 0 || emp.getProbationEndDate() == null) return;
        ProbationSettings s = loadSettings();
        LocalDate oldDefault = defaultEndDate(s, oldJoiningDate, emp.getEmploymentType());
        if (!emp.getProbationEndDate().equals(oldDefault)) return;
        LocalDate newDefault = defaultEndDate(s, emp.getJoiningDate(), emp.getEmploymentType());
        if (newDefault == null || newDefault.equals(oldDefault)) return;
        emp.setProbationEndDate(newDefault);
        event(emp.getUserId(), ProbationEvent.REVISED, oldDefault, newDefault, null, "Joining date changed", actorId);
    }

    // ── HR list / detail ─────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public ListResponse list(String filter) {
        LocalDate today = LocalDate.now();
        List<Employee> all = employeeRepository.findAllActiveWithDetails();
        Map<UUID, String> managers = managerNames(all);
        long onProbation = 0, endingSoon = 0, overdue = 0, confirmed30 = 0, notSet = 0;
        List<ProbationRow> rows = new ArrayList<>();
        for (Employee e : all) {
            Status st = status(e, today);
            boolean soon = isEndingSoon(e, st, today);
            boolean recentConfirm = st == Status.CONFIRMED && !e.getConfirmationDate().isBefore(today.minusDays(30));
            if (st == Status.ON_PROBATION || st == Status.EXTENDED) onProbation++;
            if (soon) endingSoon++;
            if (st == Status.OVERDUE) overdue++;
            if (recentConfirm) confirmed30++;
            if (st == Status.NOT_APPLICABLE) notSet++;
            boolean include = switch (filter == null ? "ACTIVE" : filter.toUpperCase()) {
                case "ENDING_SOON" -> soon;
                case "OVERDUE" -> st == Status.OVERDUE;
                case "CONFIRMED" -> st == Status.CONFIRMED;
                case "NOT_SET" -> st == Status.NOT_APPLICABLE;
                case "ALL" -> true;
                default -> st == Status.ON_PROBATION || st == Status.EXTENDED || st == Status.OVERDUE;
            };
            if (include) rows.add(row(e, st, today, managers.get(e.getUserId())));
        }
        rows.sort(Comparator.comparing(ProbationRow::probationEndDate, Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(ProbationRow::fullName, Comparator.nullsLast(String.CASE_INSENSITIVE_ORDER)));
        return new ListResponse(rows, new Stats(onProbation, endingSoon, overdue, confirmed30, notSet));
    }

    @Transactional(readOnly = true)
    public Detail detail(UUID userId) {
        Employee e = employee(userId);
        return new Detail(row(e, status(e, LocalDate.now()), LocalDate.now(), managerName(userId)),
                loadSettings().getMaxExtensions(), history(userId));
    }

    // ── HR actions ───────────────────────────────────────────────────────────

    /** Set or revise the end date (null = not on probation). Not allowed once confirmed. */
    @Transactional
    public Detail setEndDate(UUID userId, SetRequest req, String actorEmail) {
        User actor = actor(actorEmail);
        Employee e = employee(userId);
        if (e.getConfirmationDate() != null) {
            throw new IllegalStateException("This employee is already confirmed; probation can no longer be changed.");
        }
        LocalDate old = e.getProbationEndDate();
        LocalDate next = req.probationEndDate();
        if (Objects.equals(old, next)) return detail(userId);
        if (next != null) requireOnOrAfterJoining(e, next, "Probation end date");
        e.setProbationEndDate(next);
        save(e);
        String ev = next == null ? ProbationEvent.REMOVED : old == null ? ProbationEvent.SET : ProbationEvent.REVISED;
        event(userId, ev, old, next, null, trim(req.note()), actor.getId());
        audit(actor, "PROBATION_" + ev, e, old, null);
        if (next != null) {
            notifyEmployeeAndManager(e, "PROBATION_UPDATED", "Probation end date updated",
                    "Probation for " + e.getFullName() + " now ends on " + FMT.format(next) + ".");
        }
        return detail(userId);
    }

    @Transactional
    public Detail extend(UUID userId, ExtendRequest req, String actorEmail) {
        User actor = actor(actorEmail);
        Employee e = employee(userId);
        if (e.getConfirmationDate() != null) throw new IllegalStateException("This employee is already confirmed.");
        LocalDate old = e.getProbationEndDate();
        if (old == null) throw new IllegalStateException("This employee is not on probation. Set a probation end date first.");
        if (!req.newEndDate().isAfter(old)) {
            throw new IllegalArgumentException("The new end date must be after the current one (" + FMT.format(old) + ").");
        }
        int max = loadSettings().getMaxExtensions();
        if (e.getProbationExtensionCount() >= max) {
            throw new IllegalStateException("Probation has already been extended " + e.getProbationExtensionCount()
                    + " time(s), the most the probation policy allows (" + max + ").");
        }
        e.setProbationEndDate(req.newEndDate());
        e.setProbationExtensionCount(e.getProbationExtensionCount() + 1);
        save(e);
        event(userId, ProbationEvent.EXTENDED, old, req.newEndDate(), null, req.reason().trim(), actor.getId());
        audit(actor, "PROBATION_EXTENDED", e, old, req.reason().trim());
        // The reason goes to the employee, as the form tells HR. Not to the manager, who was never promised it.
        String message = "Probation for " + e.getFullName() + " has been extended to " + FMT.format(req.newEndDate()) + ".";
        notificationService.send(userId, "PROBATION_EXTENDED", "Probation extended",
                message + " Reason: " + req.reason().trim(), "/profile");
        notifyManager(e, "PROBATION_EXTENDED", "Probation extended", message);
        return detail(userId);
    }

    @Transactional
    public Detail confirm(UUID userId, ConfirmRequest req, String actorEmail) {
        User actor = actor(actorEmail);
        Employee e = employee(userId);
        if (e.getConfirmationDate() != null) throw new IllegalStateException("This employee is already confirmed.");
        requireOnOrAfterJoining(e, req.confirmationDate(), "Confirmation date");
        doConfirm(e, req.confirmationDate(), ProbationEvent.CONFIRMED, trim(req.note()), actor.getId());
        audit(actor, "PROBATION_CONFIRMED", e, e.getProbationEndDate(), trim(req.note()));
        return detail(userId);
    }

    private void doConfirm(Employee e, LocalDate date, String ev, String note, UUID actorId) {
        e.setConfirmationDate(date);
        save(e);
        event(e.getUserId(), ev, e.getProbationEndDate(), e.getProbationEndDate(), date, note, actorId);
        notifyEmployeeAndManager(e, "PROBATION_CONFIRMED", "Employment confirmed",
                e.getFullName() + " is confirmed with effect from " + FMT.format(date) + ".");
    }

    // ── Daily job (ProbationScheduler) ───────────────────────────────────────

    /** Reminders before the end date, a notice (or auto-confirmation) after it. Idempotent per end date. */
    @Transactional
    public int runDaily(LocalDate today) {
        ProbationSettings s = loadSettings();
        int actions = 0;
        for (Employee e : employeeRepository.findAllActiveWithDetails()) {
            LocalDate end = e.getProbationEndDate();
            if (end == null || e.getConfirmationDate() != null) continue;
            long daysLeft = ChronoUnit.DAYS.between(today, end);
            if (daysLeft >= 0 && daysLeft <= s.getReminderDaysBefore() && !end.equals(e.getProbationReminderSentFor())) {
                notifyManagerAndHr(e, "PROBATION_ENDING", "Probation ending soon",
                        "Probation for " + e.getFullName() + " ends on " + FMT.format(end)
                                + ". Please confirm, or extend it with a reason.");
                e.setProbationReminderSentFor(end);
                employeeRepository.save(e);
                actions++;
            } else if (today.isAfter(end) && !end.equals(e.getProbationDueNotifiedFor())) {
                e.setProbationDueNotifiedFor(end);
                if (s.isAutoConfirm()) {
                    doConfirm(e, end.plusDays(1), ProbationEvent.AUTO_CONFIRMED,
                            "Confirmed automatically: no decision by the probation end date", null);
                    notifyHr(e, "PROBATION_CONFIRMED", "Employee auto-confirmed",
                            e.getFullName() + " was confirmed automatically from " + FMT.format(end.plusDays(1)) + ".");
                } else {
                    employeeRepository.save(e);
                    notifyManagerAndHr(e, "PROBATION_OVERDUE", "Probation ended — confirmation pending",
                            "Probation for " + e.getFullName() + " ended on " + FMT.format(end)
                                    + " with no decision. Please confirm or extend it.");
                }
                actions++;
            }
        }
        return actions;
    }

    // ── Helpers ──────────────────────────────────────────────────────────────

    private static boolean isEndingSoon(Employee e, Status st, LocalDate today) {
        return (st == Status.ON_PROBATION || st == Status.EXTENDED) && e.getProbationEndDate() != null
                && !e.getProbationEndDate().isAfter(today.plusDays(ENDING_SOON_DAYS));
    }

    private ProbationRow row(Employee e, Status st, LocalDate today, String managerName) {
        Integer daysRemaining = e.getProbationEndDate() != null && st != Status.CONFIRMED
                ? (int) ChronoUnit.DAYS.between(today, e.getProbationEndDate()) : null;
        return new ProbationRow(e.getUserId(), e.getEmployeeCode(), e.getFullName(),
                e.getDepartment() != null ? e.getDepartment().getName() : null,
                e.getDesignation() != null ? e.getDesignation().getTitle() : null,
                e.getEmploymentType(), managerName, e.getJoiningDate(), e.getProbationEndDate(),
                e.getConfirmationDate(), e.getProbationExtensionCount(), st.name(), daysRemaining);
    }

    private List<EventDto> history(UUID userId) {
        List<ProbationEvent> events = eventRepository.findByEmployeeUserIdOrderByCreatedAtDesc(userId);
        Map<UUID, String> names = new HashMap<>();
        for (ProbationEvent ev : events) {
            if (ev.getActorId() != null) names.computeIfAbsent(ev.getActorId(),
                    id -> employeeRepository.findById(id).map(Employee::getFullName).orElse(null));
        }
        return events.stream().map(ev -> new EventDto(ev.getId(), ev.getEvent(), ev.getOldEndDate(), ev.getNewEndDate(),
                ev.getConfirmationDate(), ev.getNote(), ev.getActorId() == null ? "System" : names.get(ev.getActorId()),
                ev.getCreatedAt())).toList();
    }

    private Map<UUID, String> managerNames(List<Employee> all) {
        Map<UUID, String> nameById = new HashMap<>();
        for (Employee e : all) nameById.put(e.getUserId(), e.getFullName());
        Map<UUID, String> out = new HashMap<>();
        for (Employee e : all) {
            if (e.getProbationEndDate() == null && e.getConfirmationDate() == null) continue;
            historyRepository.findByEmployeeUserIdAndEffectiveToIsNull(e.getUserId())
                    .map(EmployeeManagerHistory::getManagerUserId)
                    .ifPresent(m -> out.put(e.getUserId(), nameById.get(m)));
        }
        return out;
    }

    private String managerName(UUID userId) {
        return managerId(userId).flatMap(employeeRepository::findById).map(Employee::getFullName).orElse(null);
    }

    private Optional<UUID> managerId(UUID userId) {
        return historyRepository.findByEmployeeUserIdAndEffectiveToIsNull(userId).map(EmployeeManagerHistory::getManagerUserId);
    }

    private void notifyEmployeeAndManager(Employee e, String type, String title, String message) {
        notificationService.send(e.getUserId(), type, title, message, "/profile");
        notifyManager(e, type, title, message);
    }

    private void notifyManager(Employee e, String type, String title, String message) {
        managerId(e.getUserId()).ifPresent(m -> notificationService.send(m, type, title, message, "/profile/" + e.getUserId()));
    }

    private void notifyManagerAndHr(Employee e, String type, String title, String message) {
        Set<UUID> sent = new HashSet<>();
        managerId(e.getUserId()).ifPresent(m -> {
            notificationService.send(m, type, title, message, "/profile/" + e.getUserId());
            sent.add(m);
        });
        for (UUID hr : permissionService.activeUserIdsWithAuthority(HR_MODULE, "EDIT", "ALL")) {
            if (hr.equals(e.getUserId()) || !sent.add(hr)) continue;
            notificationService.send(hr, type, title, message, "/onboarding?tab=probation");
        }
    }

    private void notifyHr(Employee e, String type, String title, String message) {
        for (UUID hr : permissionService.activeUserIdsWithAuthority(HR_MODULE, "EDIT", "ALL")) {
            if (hr.equals(e.getUserId())) continue;
            notificationService.send(hr, type, title, message, "/onboarding?tab=probation");
        }
    }

    private void event(UUID userId, String ev, LocalDate oldEnd, LocalDate newEnd, LocalDate confirmed, String note, UUID actorId) {
        eventRepository.save(ProbationEvent.builder().employeeUserId(userId).event(ev).oldEndDate(oldEnd)
                .newEndDate(newEnd).confirmationDate(confirmed).note(note).actorId(actorId).build());
    }

    private void audit(User actor, String action, Employee e, LocalDate oldEnd, String note) {
        Map<String, Object> before = new LinkedHashMap<>();
        before.put("probationEndDate", oldEnd != null ? oldEnd.toString() : null);
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("probationEndDate", e.getProbationEndDate() != null ? e.getProbationEndDate().toString() : null);
        after.put("confirmationDate", e.getConfirmationDate() != null ? e.getConfirmationDate().toString() : null);
        after.put("extensionCount", e.getProbationExtensionCount());
        if (note != null) after.put("note", note);
        auditService.log(actor.getId(), action, e.getUserId(), auditSnapshot.toJson(before), auditSnapshot.toJson(after));
    }

    private void save(Employee e) {
        employeeRepository.save(e);
        // Leave eligibility / policy assignment re-read the probation dates (same signal as a joining-date change).
        eventPublisher.publishEvent(new EmployeeAttributesChangedEvent(e.getUserId()));
    }

    private static void requireOnOrAfterJoining(Employee e, LocalDate date, String label) {
        if (e.getJoiningDate() != null && date.isBefore(e.getJoiningDate())) {
            throw new IllegalArgumentException(label + " cannot be before the joining date (" + FMT.format(e.getJoiningDate()) + ").");
        }
    }

    private Employee employee(UUID userId) {
        return employeeRepository.findById(userId).orElseThrow(() -> new NoSuchElementException("Employee not found"));
    }

    private User actor(String email) {
        return userRepository.findByEmail(email).orElseThrow(() -> new IllegalStateException("Actor not found"));
    }

    private static String trim(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    private static SettingsDto toDto(ProbationSettings s) {
        return new SettingsDto(s.isEnabled(), s.getDefaultMonths(), s.getFullTimeMonths(), s.getPartTimeMonths(),
                s.getContractMonths(), s.getInternMonths(), s.getReminderDaysBefore(), s.getMaxExtensions(), s.isAutoConfirm());
    }

    private static Map<String, Object> settingsMap(ProbationSettings s) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("enabled", s.isEnabled());
        m.put("defaultMonths", s.getDefaultMonths());
        m.put("fullTimeMonths", s.getFullTimeMonths());
        m.put("partTimeMonths", s.getPartTimeMonths());
        m.put("contractMonths", s.getContractMonths());
        m.put("internMonths", s.getInternMonths());
        m.put("reminderDaysBefore", s.getReminderDaysBefore());
        m.put("maxExtensions", s.getMaxExtensions());
        m.put("autoConfirm", s.isAutoConfirm());
        return m;
    }
}
