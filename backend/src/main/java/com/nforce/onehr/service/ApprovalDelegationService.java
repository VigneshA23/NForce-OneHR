package com.nforce.onehr.service;

import com.nforce.onehr.config.AttendanceProperties;
import com.nforce.onehr.dto.ApprovalDelegationDtos.Candidate;
import com.nforce.onehr.dto.ApprovalDelegationDtos.CreateDelegationRequest;
import com.nforce.onehr.dto.ApprovalDelegationDtos.DelegationDto;
import com.nforce.onehr.dto.ApprovalDelegationDtos.MyDelegations;
import com.nforce.onehr.entity.ApprovalDelegation;
import com.nforce.onehr.entity.Employee;
import com.nforce.onehr.entity.User;
import com.nforce.onehr.repository.ApprovalDelegationRepository;
import com.nforce.onehr.repository.EmployeeRepository;
import com.nforce.onehr.repository.UserRepository;
import com.nforce.onehr.security.EffectivePermissionService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * LV-12: an approver hands their leave approvals to a named user for a date range — e.g. while they are on leave.
 * <p>
 * The delegate must be able to approve leave themselves ({@code leave:APPROVE:TEAM}: the approval endpoints require
 * it), and a delegator has at most one delegate on any day. Delegation is one hop (a delegate's own delegation
 * isn't followed) and covers the requests waiting for the delegator personally — their direct reports' leave and
 * chain levels naming them — never the HR pool (another HR approver is always there). Revoking ends it at once.
 */
@Service
@RequiredArgsConstructor
public class ApprovalDelegationService {

    static final String LEAVE_APPROVER_AUTHORITY = "leave:APPROVE:TEAM";
    /** The longest delegation that can be set up in one go. */
    static final int MAX_DAYS = 180;
    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ofPattern("d MMM yyyy");

    private final ApprovalDelegationRepository repository;
    private final UserRepository userRepository;
    private final EmployeeRepository employeeRepository;
    private final EffectivePermissionService effectivePermissionService;
    private final AuditService auditService;
    private final AuditSnapshotSerializer auditSnapshot;
    private final NotificationService notificationService;
    private final AttendanceProperties attendanceProperties;

    // ── Self-service ──

    @Transactional(readOnly = true)
    public MyDelegations mine(String actorEmail) {
        User actor = requireActor(actorEmail);
        LocalDate today = today();
        List<ApprovalDelegation> rows = repository.findCurrentFor(actor.getId(), ApprovalDelegation.LEAVE, today);
        Set<UUID> people = new HashSet<>();
        rows.forEach(d -> { people.add(d.getDelegatorUserId()); people.add(d.getDelegateUserId()); });
        Map<UUID, String> names = names(people);
        List<DelegationDto> given = rows.stream().filter(d -> d.getDelegatorUserId().equals(actor.getId()))
                .map(d -> toDto(d, names, true, today)).toList();
        List<DelegationDto> received = rows.stream().filter(d -> d.getDelegateUserId().equals(actor.getId()))
                .map(d -> toDto(d, names, false, today)).toList();
        return new MyDelegations(given, received, candidates(actor.getId()));
    }

    @Transactional
    public DelegationDto create(CreateDelegationRequest req, String actorEmail) {
        User actor = requireActor(actorEmail);
        LocalDate today = today();
        if (req.delegateUserId().equals(actor.getId())) {
            throw new IllegalArgumentException("Choose someone other than yourself");
        }
        User delegate = userRepository.findById(req.delegateUserId())
                .filter(u -> u.isActive() && u.getDeletedAt() == null)
                .orElseThrow(() -> new IllegalArgumentException("The person you chose is not an active user"));
        if (!effectivePermissionService.hasAuthority(delegate, LEAVE_APPROVER_AUTHORITY)) {
            throw new IllegalArgumentException(name(delegate.getId()) + " can't approve leave, so they can't approve for you");
        }
        if (req.endDate().isBefore(req.startDate())) {
            throw new IllegalArgumentException("End date cannot be before start date");
        }
        if (req.startDate().isBefore(today)) {
            throw new IllegalArgumentException("A delegation can't start in the past");
        }
        if (req.startDate().plusDays(MAX_DAYS - 1L).isBefore(req.endDate())) {
            throw new IllegalArgumentException("A delegation can last at most " + MAX_DAYS + " days");
        }
        List<ApprovalDelegation> overlapping = repository.findOverlapping(actor.getId(), ApprovalDelegation.LEAVE,
                req.startDate(), req.endDate());
        if (!overlapping.isEmpty()) {
            ApprovalDelegation o = overlapping.get(0);
            throw new IllegalArgumentException("You already hand your approvals to " + name(o.getDelegateUserId())
                    + " from " + fmt(o.getStartDate()) + " to " + fmt(o.getEndDate()) + ". Revoke that first.");
        }
        String reason = req.reason() == null || req.reason().isBlank() ? null : req.reason().trim();
        ApprovalDelegation d = repository.save(ApprovalDelegation.builder()
                .delegatorUserId(actor.getId()).delegateUserId(delegate.getId())
                .startDate(req.startDate()).endDate(req.endDate()).reason(reason)
                .createdBy(actor.getId()).build());
        auditService.log(actor.getId(), "APPROVAL_DELEGATION_CREATED", d.getId(), null, auditSnapshot.toJson(snapshot(d)));
        notificationService.send(delegate.getId(), "LEAVE_APPROVAL_DELEGATED", "Leave Approvals Delegated to You",
                name(actor.getId()) + " has handed you their leave approvals from " + fmt(d.getStartDate()) + " to "
                        + fmt(d.getEndDate()) + (reason != null ? ". Note: " + reason : "."),
                "/approvals?type=LEAVE");
        return toDto(d, names(Set.of(actor.getId(), delegate.getId())), true, today);
    }

    /** The delegator ends a delegation (current or upcoming) at once. */
    @Transactional
    public void revoke(UUID id, String actorEmail) {
        User actor = requireActor(actorEmail);
        ApprovalDelegation d = repository.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("Delegation not found"));
        if (!d.getDelegatorUserId().equals(actor.getId())) {
            throw new AccessDeniedException("You can only revoke a delegation you gave");
        }
        if (d.getRevokedAt() != null) {
            throw new IllegalStateException("This delegation is already revoked");
        }
        String before = auditSnapshot.toJson(snapshot(d));
        d.setRevokedAt(Instant.now());
        d.setRevokedBy(actor.getId());
        repository.save(d);
        auditService.log(actor.getId(), "APPROVAL_DELEGATION_REVOKED", d.getId(), before, auditSnapshot.toJson(snapshot(d)));
        notificationService.send(d.getDelegateUserId(), "LEAVE_APPROVAL_DELEGATED", "Leave Approval Delegation Ended",
                name(actor.getId()) + " has taken back their leave approvals (" + fmt(d.getStartDate()) + " to "
                        + fmt(d.getEndDate()) + ").", "/approvals?type=LEAVE");
    }

    // ── Lookups used by leave approval ──

    /** Is {@code delegateId} approving for {@code delegatorId} on {@code date}? */
    @Transactional(readOnly = true)
    public boolean isDelegate(UUID delegatorId, UUID delegateId, LocalDate date) {
        if (delegatorId == null || delegateId == null || delegatorId.equals(delegateId)) return false;
        return repository.findActiveFrom(List.of(delegatorId), ApprovalDelegation.LEAVE, date).stream()
                .anyMatch(d -> d.getDelegateUserId().equals(delegateId));
    }

    /** Who approves for each of {@code delegatorIds} on {@code date} (delegator -> delegate). */
    @Transactional(readOnly = true)
    public Map<UUID, UUID> activeDelegates(Collection<UUID> delegatorIds, LocalDate date) {
        if (delegatorIds.isEmpty()) return Map.of();
        Map<UUID, UUID> out = new HashMap<>();
        for (ApprovalDelegation d : repository.findActiveFrom(delegatorIds, ApprovalDelegation.LEAVE, date)) {
            out.putIfAbsent(d.getDelegatorUserId(), d.getDelegateUserId());
        }
        return out;
    }

    /** Whose approvals {@code delegateId} holds on {@code date}. */
    @Transactional(readOnly = true)
    public Set<UUID> delegatorsFor(UUID delegateId, LocalDate date) {
        return repository.findActiveTo(delegateId, ApprovalDelegation.LEAVE, date).stream()
                .map(ApprovalDelegation::getDelegatorUserId).collect(Collectors.toSet());
    }

    public LocalDate today() {
        return LocalDate.now(ZoneId.of(attendanceProperties.getZone()));
    }

    // ── Helpers ──

    private List<Candidate> candidates(UUID self) {
        Set<UUID> ids = new HashSet<>(effectivePermissionService.activeUserIdsWithAuthority("leave", "APPROVE", "TEAM"));
        ids.remove(self);
        if (ids.isEmpty()) return List.of();
        Map<UUID, Employee> employees = employeeRepository.findAllById(ids).stream()
                .collect(Collectors.toMap(Employee::getUserId, e -> e, (a, b) -> a));
        return userRepository.findAllById(ids).stream()
                .map(u -> {
                    Employee e = employees.get(u.getId());
                    return new Candidate(u.getId(), e != null ? e.getFullName() : u.getEmail(), e != null ? e.getEmployeeCode() : null);
                })
                .sorted(Comparator.comparing(Candidate::name, String.CASE_INSENSITIVE_ORDER))
                .toList();
    }

    private DelegationDto toDto(ApprovalDelegation d, Map<UUID, String> names, boolean given, LocalDate today) {
        return new DelegationDto(d.getId(), d.getDelegatorUserId(), names.getOrDefault(d.getDelegatorUserId(), "Unknown"),
                d.getDelegateUserId(), names.getOrDefault(d.getDelegateUserId(), "Unknown"), d.getStartDate(), d.getEndDate(),
                d.getReason(), d.coversDate(today) ? "ACTIVE" : "UPCOMING", given, d.getCreatedAt());
    }

    private Map<String, Object> snapshot(ApprovalDelegation d) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("delegator", d.getDelegatorUserId().toString());
        m.put("delegate", d.getDelegateUserId().toString());
        m.put("startDate", d.getStartDate().toString());
        m.put("endDate", d.getEndDate().toString());
        if (d.getReason() != null) m.put("reason", d.getReason());
        if (d.getRevokedAt() != null) m.put("revokedAt", d.getRevokedAt().toString());
        return m;
    }

    private Map<UUID, String> names(Collection<UUID> ids) {
        Map<UUID, String> out = new HashMap<>();
        employeeRepository.findAllById(ids).forEach(e -> out.put(e.getUserId(), e.getFullName()));
        for (UUID id : ids) {
            if (!out.containsKey(id)) out.put(id, userRepository.findById(id).map(User::getEmail).orElse("Unknown"));
        }
        return out;
    }

    private String name(UUID id) {
        return names(List.of(id)).get(id);
    }

    private static String fmt(LocalDate d) {
        return d.format(DATE_FMT);
    }

    private User requireActor(String email) {
        return userRepository.findByEmail(email).orElseThrow(() -> new IllegalStateException("Actor not found"));
    }
}
