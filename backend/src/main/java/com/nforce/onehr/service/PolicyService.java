package com.nforce.onehr.service;

import com.nforce.onehr.dto.doc.*;
import com.nforce.onehr.entity.Employee;
import com.nforce.onehr.entity.Policy;
import com.nforce.onehr.entity.PolicyAcknowledgment;
import com.nforce.onehr.entity.Role;
import com.nforce.onehr.entity.User;
import com.nforce.onehr.repository.*;
import com.nforce.onehr.security.EffectivePermissionService;
import com.nforce.onehr.util.RoleUtils;
import com.nforce.onehr.util.AttachmentValidator;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class PolicyService {

    // Audience targeting (who a policy is addressed to / must acknowledge it), not access control.
    static final Set<String> ALL_ROLE_CODES = Set.of("EMPLOYEE", "MANAGER", "HR_ADMIN", "SUPER_ADMIN");

    // Policy notification "Open Related Page" destination — every recipient, regardless of
    // role, lands on their own self-scoped My Documents & Policies → Policies tab, never the
    // HR/admin policy-management page.
    private static final String POLICIES_TAB_LINK = "/my-documents?tab=policies";

    private final PolicyRepository policyRepo;
    private final PolicyAcknowledgmentRepository ackRepo;
    private final UserRepository userRepo;
    private final EmployeeRepository employeeRepo;
    private final NotificationService notificationService;
    private final EffectivePermissionService effectivePermissionService;

    // Field-injected (like DocumentService's audit) so existing constructor call sites keep working; null in unit tests.
    // PolicyService wrote no audit at all before HR Revert (D7); success rows are written after commit.
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private AuditService auditService;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.nforce.onehr.service.revert.RevertJournal revertJournal;

    // ── Employee: my policies (filtered by audience) ──

    @Transactional(readOnly = true)
    public List<PolicyResponse> myPolicies(String actorEmail) {
        User actor = requireUser(actorEmail);
        // EMPLOYEE is baseline for everyone, whether or not an EMPLOYEE role row exists.
        Set<String> actorRoles = RoleUtils.effectiveRoleCodes(actor.getRoles());
        UUID actorId = actor.getId();

        List<PolicyListItem> active = policyRepo.findActiveListItems();
        List<PolicyListItem> applicable = active.stream()
                .filter(p -> matchesAudience(p.getAudience(), actorRoles))
                .collect(Collectors.toList());

        Map<Long, PolicyAcknowledgment> myAcks = ackRepo.findByEmployeeUserIdOrderByPolicy_PublishedAtDesc(actorId).stream()
                .collect(Collectors.toMap(a -> a.getPolicy().getId(), a -> a, (a, b) -> a));

        return applicable.stream().map(p -> {
            PolicyAcknowledgment ack = myAcks.get(p.getId());
            // No row (e.g. joined after publishing) means not acknowledged, never "unknown".
            return PolicyResponse.from(p, ack != null && ack.getAcknowledgedAt() != null,
                    ack != null ? ack.getAcknowledgedAt() : null);
        }).collect(Collectors.toList());
    }

    @Transactional(readOnly = true)
    public long countPendingRequiredForEmployee(String actorEmail) {
        return myPolicies(actorEmail).stream()
                .filter(p -> p.isRequired() && !Boolean.TRUE.equals(p.getAcknowledged()))
                .count();
    }

    // ── Employee: acknowledge policy ──

    @Transactional
    public void acknowledge(String actorEmail, Long policyId) {
        UUID actorId = requireUser(actorEmail).getId();
        PolicyAcknowledgment ack = ackRepo.findByPolicyIdAndEmployeeUserId(policyId, actorId)
                .orElseGet(() -> PolicyAcknowledgment.builder()
                        .policy(policyRepo.findById(policyId)
                                .filter(Policy::isActive)
                                .orElseThrow(() -> new NoSuchElementException("Policy not found")))
                        .employeeUserId(actorId)
                        .build());
        if (ack.getAcknowledgedAt() != null) return;
        ack.setAcknowledgedAt(Instant.now());
        ackRepo.save(ack);
    }

    // ── HR/SA: list all policies ──

    @Transactional(readOnly = true)
    public List<PolicyResponse> listAll(String actorEmail) {
        requireAuthority(actorEmail, "policies:VIEW:ALL");
        return policyRepo.findAllListItems().stream()
                .map(p -> PolicyResponse.from(p, null, null))
                .collect(Collectors.toList());
    }

    // ── HR/SA: publish new policy ──

    @Transactional
    public PolicyResponse publish(String actorEmail, PublishPolicyRequest req, MultipartFile attachment) throws IOException {
        User actor = requireUser(actorEmail);
        requireAuthority(actorEmail, "policies:CREATE:ALL");

        policyRepo.findByTitleOrderByPublishedAtDesc(req.getTitle()).forEach(old -> {
            old.setActive(false);
            policyRepo.save(old);
        });

        Policy.PolicyBuilder builder = Policy.builder()
                .title(req.getTitle())
                .version(req.getVersion())
                .description(req.getDescription())
                .audience(req.getAudience() != null ? req.getAudience() : "All Employees")
                .required(req.isRequired())
                .publishedBy(actor.getId())
                .publishedAt(Instant.now());
        if (attachment != null && !attachment.isEmpty()) {
            attachBuilder(builder, attachment);
        }
        Policy p = builder.build();
        p = policyRepo.save(p);

        seedAcknowledgmentsAndNotify(p, "New Policy: " + p.getTitle(),
                "Please review and acknowledge version " + p.getVersion() + ".");
        audit(actor.getId(), "POLICY_PUBLISHED", p, null, Map.of("title", p.getTitle(), "version", p.getVersion()));

        return PolicyResponse.from(p);
    }

    /** Gate for the bulk-import endpoints (template / validate / import) — same permission as single publish. */
    public void requireCanCreate(String actorEmail) {
        requireAuthority(actorEmail, "policies:CREATE:ALL");
    }

    // ── HR/SA: Bulk Add — publish already-validated rows through publish(), all or nothing ──
    // One transaction around every publish() call (they join it): any failure rolls back every new
    // policy, its acknowledgment rows, the same-title supersede, and the POLICY_PUBLISHED
    // notifications — those are plain rows written by NotificationService.send in this same
    // transaction (no email/push), so employees only ever see them once the whole batch commits.

    @Transactional
    public int bulkPublish(String actorEmail, List<PublishPolicyRequest> reqs) {
        requireAuthority(actorEmail, "policies:CREATE:ALL");
        for (PublishPolicyRequest req : reqs) {
            try {
                publish(actorEmail, req, null);
            } catch (IOException e) {
                throw new IllegalStateException(e); // unreachable: IOException only comes from an attachment
            }
        }
        return reqs.size();
    }

    // ── HR/SA: attach a document (image/PDF/Word) to a policy ──
    // Same validate-then-store pattern as HelpdeskService#applyAttachment (10MB/allow-list rule
    // shared via AttachmentValidator) — a policy has at most one attachment, so a re-upload
    // simply replaces it rather than versioning like EmployeeDocument does. Separate from
    // publish()/publishNewVersion() (which also accept an attachment inline) so HR can attach or
    // replace a document without republishing.

    @Transactional
    public PolicyResponse uploadAttachment(String actorEmail, Long policyId, MultipartFile file) throws IOException {
        requireAuthority(actorEmail, "policies:EDIT:ALL");
        UUID actorId = requireUser(actorEmail).getId();
        Policy p = policyRepo.findById(policyId)
                .orElseThrow(() -> new NoSuchElementException("Policy not found: " + policyId));
        AttachmentValidator.validate(file);
        String previous = p.getAttachmentName();
        p.setAttachmentName(file.getOriginalFilename());
        p.setAttachmentType(file.getContentType());
        p.setAttachmentSize(file.getSize());
        p.setAttachmentData(file.getBytes());
        // Not revertible: the previous file's bytes are not kept.
        audit(actorId, "POLICY_ATTACHMENT_REPLACED", p, previous == null ? null : Map.of("attachment", previous),
                Map.of("attachment", String.valueOf(p.getAttachmentName())));
        return PolicyResponse.from(policyRepo.save(p));
    }

    // ── HR/SA: publish a substantive new version of an existing policy ──
    //
    // Separate from editPolicy (metadata-only, same version, acknowledgments untouched). This
    // increments the version, makes the new content current, and requires every employee to
    // re-acknowledge — previous acknowledgments stay attached to the superseded version's row and
    // are preserved for audit, never deleted or mutated.

    @Transactional
    public PolicyResponse publishNewVersion(String actorEmail, Long policyId, PublishPolicyVersionRequest req,
                                             MultipartFile attachment) throws IOException {
        User actor = requireUser(actorEmail);
        requireAuthority(actorEmail, "policies:EDIT:ALL");

        Policy current = policyRepo.findById(policyId)
                .orElseThrow(() -> new NoSuchElementException("Policy not found: " + policyId));

        // Flush the supersede before inserting the new version's acknowledgment rows below — not
        // required for correctness here (no uniqueness constraint spans policy rows), but keeps
        // the write order explicit and matches the document-versioning supersede-then-insert
        // pattern.
        boolean previousWasActive = current.isActive();
        current.setActive(false);
        policyRepo.saveAndFlush(current);

        String title = notBlank(req.getTitle(), current.getTitle());
        String description = notBlank(req.getDescription(), current.getDescription());
        String audience = notBlank(req.getAudience(), current.getAudience());
        boolean required = req.getRequired() != null ? req.getRequired() : current.isRequired();
        String version = notBlank(req.getVersion(), suggestNextVersion(current.getVersion()));

        Policy.PolicyBuilder builder = Policy.builder()
                .title(title)
                .version(version)
                .versionNumber(current.getVersionNumber() + 1)
                .previousVersionId(current.getId())
                .description(description)
                .audience(audience)
                .required(required)
                .publishedBy(actor.getId())
                .publishedAt(Instant.now())
                .active(true);
        if (attachment != null && !attachment.isEmpty()) {
            attachBuilder(builder, attachment);
        } else {
            // No new file supplied — carry the previous version's attachment forward so it isn't
            // silently dropped when HR only changes text fields.
            builder.attachmentName(current.getAttachmentName())
                    .attachmentType(current.getAttachmentType())
                    .attachmentSize(current.getAttachmentSize())
                    .attachmentData(current.getAttachmentData());
        }
        Policy p = builder.build();
        p = policyRepo.save(p);

        seedAcknowledgmentsAndNotify(p, "Updated Policy: " + p.getTitle(),
                "A new version (" + p.getVersion() + ") has been published. Please review and acknowledge again.");
        audit(actor.getId(), "POLICY_VERSION_PUBLISHED", p, Map.of("previousVersionId", current.getId(), "version", current.getVersion()),
                Map.of("version", p.getVersion(), "versionNumber", p.getVersionNumber()));
        journal(actor.getId(), com.nforce.onehr.service.revert.PolicyRevertHandler.VERSION_PUBLISHED, p, "Version " + p.getVersion() + " of " + p.getTitle() + " published",
                com.nforce.onehr.service.revert.RevertStates.state("active", false, "previousActive", previousWasActive),
                com.nforce.onehr.service.revert.PolicyRevertHandler.versionState(p, current));

        return PolicyResponse.from(p);
    }

    // ── HR/SA: this policy's version chain, oldest first, for grouped acknowledgment history ──

    @Transactional(readOnly = true)
    public List<PolicyResponse> getVersionHistory(String actorEmail, Long policyId) {
        requireAuthority(actorEmail, "policies:VIEW:ALL");
        Policy anchor = policyRepo.findById(policyId)
                .orElseThrow(() -> new NoSuchElementException("Policy not found: " + policyId));

        LinkedList<Policy> chain = new LinkedList<>();
        chain.add(anchor);

        Policy cursor = anchor;
        while (cursor.getPreviousVersionId() != null) {
            Long previousId = cursor.getPreviousVersionId();
            cursor = policyRepo.findById(previousId)
                    .orElseThrow(() -> new NoSuchElementException("Policy not found: " + previousId));
            chain.addFirst(cursor);
        }
        cursor = anchor;
        Optional<Policy> next = policyRepo.findByPreviousVersionId(cursor.getId());
        while (next.isPresent()) {
            cursor = next.get();
            chain.addLast(cursor);
            next = policyRepo.findByPreviousVersionId(cursor.getId());
        }

        return chain.stream().map(PolicyResponse::from).collect(Collectors.toList());
    }

    private void seedAcknowledgmentsAndNotify(Policy p, String notificationTitle, String notificationMessage) {
        Set<String> audienceRoles = parseAudienceToRoleCodes(p.getAudience());
        // An audience naming EMPLOYEE means everyone (the baseline), regardless of role rows.
        List<Employee> targetEmployees = audienceRoles.equals(ALL_ROLE_CODES) || audienceRoles.contains("EMPLOYEE")
                ? employeeRepo.findAllActiveWithDetails()
                : employeeRepo.findActiveByRoleCodes(audienceRoles);

        for (Employee emp : targetEmployees) {
            PolicyAcknowledgment ack = PolicyAcknowledgment.builder()
                    .policy(p)
                    .employeeUserId(emp.getUserId())
                    .build();
            ackRepo.save(ack);
            notificationService.send(emp.getUserId(), "POLICY_PUBLISHED", notificationTitle, notificationMessage, POLICIES_TAB_LINK);
        }
    }

    private static void attachBuilder(Policy.PolicyBuilder builder, MultipartFile attachment) throws IOException {
        AttachmentValidator.validate(attachment);
        builder.attachmentName(attachment.getOriginalFilename())
                .attachmentType(attachment.getContentType())
                .attachmentSize(attachment.getSize())
                .attachmentData(attachment.getBytes());
    }

    // ── Attachment download (any authenticated user who can see the policy) ──

    @Transactional(readOnly = true)
    public Policy getAttachment(String actorEmail, Long policyId) {
        requireUser(actorEmail);
        Policy p = policyRepo.findById(policyId)
                .orElseThrow(() -> new NoSuchElementException("Policy not found: " + policyId));
        if (p.getAttachmentData() == null) {
            throw new NoSuchElementException("Policy has no attachment: " + policyId);
        }
        return p;
    }

    private static String notBlank(String candidate, String fallback) {
        return (candidate != null && !candidate.isBlank()) ? candidate : fallback;
    }

    // "1.0" -> "2.0", "3.2" -> "4.0"; anything unparsable falls back to "2.0" — same
    // auto-suggestion the existing PublishModal frontend already does for a same-titled republish.
    private static String suggestNextVersion(String currentVersion) {
        try {
            int major = Integer.parseInt(currentVersion.split("\\.")[0]);
            return (major + 1) + ".0";
        } catch (Exception e) {
            return "2.0";
        }
    }

    // ── HR/SA: edit policy (same version, update metadata) ──

    @Transactional
    public PolicyResponse editPolicy(String actorEmail, Long policyId, UpdatePolicyRequest req) {
        requireAuthority(actorEmail, "policies:EDIT:ALL");
        UUID actorId = requireUser(actorEmail).getId();
        Policy p = policyRepo.findById(policyId)
                .orElseThrow(() -> new NoSuchElementException("Policy not found: " + policyId));
        requireNotArchived(p);
        Map<String, Object> before = com.nforce.onehr.service.revert.PolicyRevertHandler.metadata(p);
        if (req.getTitle() != null && !req.getTitle().isBlank()) p.setTitle(req.getTitle());
        if (req.getDescription() != null && !req.getDescription().isBlank()) p.setDescription(req.getDescription());
        if (req.getAudience() != null && !req.getAudience().isBlank()) p.setAudience(req.getAudience());
        p = policyRepo.save(p);
        Map<String, Object> after = com.nforce.onehr.service.revert.PolicyRevertHandler.metadata(p);
        Map<String, Object> changedBefore = new LinkedHashMap<>();
        Map<String, Object> changedAfter = new LinkedHashMap<>();
        for (String k : after.keySet()) {
            if (!Objects.equals(before.get(k), after.get(k))) {
                changedBefore.put(k, before.get(k));
                changedAfter.put(k, after.get(k));
            }
        }
        if (!changedAfter.isEmpty()) {
            audit(actorId, "POLICY_EDITED", p, changedBefore, changedAfter);
            journal(actorId, com.nforce.onehr.service.revert.PolicyRevertHandler.EDITED, p, p.getTitle() + ": " + String.join(", ", changedAfter.keySet()) + " edited",
                    changedBefore, changedAfter);
        }
        return PolicyResponse.from(p);
    }

    // ── HR/SA: deactivate policy (soft) ──

    @Transactional
    public PolicyResponse deactivatePolicy(String actorEmail, Long policyId) {
        return setActive(actorEmail, policyId, false);
    }

    // ── HR/SA: reactivate policy ──

    @Transactional
    public PolicyResponse reactivatePolicy(String actorEmail, Long policyId) {
        return setActive(actorEmail, policyId, true);
    }

    private PolicyResponse setActive(String actorEmail, Long policyId, boolean active) {
        requireAuthority(actorEmail, "policies:EDIT:ALL");
        UUID actorId = requireUser(actorEmail).getId();
        Policy p = policyRepo.findById(policyId)
                .orElseThrow(() -> new NoSuchElementException("Policy not found: " + policyId));
        requireNotArchived(p);
        boolean was = p.isActive();
        p.setActive(active);
        p = policyRepo.save(p);
        if (was != active) {
            audit(actorId, active ? "POLICY_REACTIVATED" : "POLICY_DEACTIVATED", p, Map.of("active", was), Map.of("active", active));
            journal(actorId, active ? com.nforce.onehr.service.revert.PolicyRevertHandler.REACTIVATED : com.nforce.onehr.service.revert.PolicyRevertHandler.DEACTIVATED, p,
                    p.getTitle() + (active ? " reactivated" : " deactivated"), Map.of("active", was), Map.of("active", active));
        }
        return PolicyResponse.from(p);
    }

    // ── HR/SA: delete policy — archives it (D7) ──
    // The row and its acknowledgments are kept; it disappears from every list and from employees' policies, stops
    // counting as pending, and HR Revert (policies:REVERT) can bring it back.

    @Transactional
    public void deletePolicy(String actorEmail, Long policyId) {
        deletePolicy(actorEmail, policyId, null);
    }

    @Transactional
    public void deletePolicy(String actorEmail, Long policyId, String reason) {
        requireAuthority(actorEmail, "policies:DELETE:ALL");
        UUID actorId = requireUser(actorEmail).getId();
        Policy p = policyRepo.findById(policyId)
                .orElseThrow(() -> new NoSuchElementException("Policy not found: " + policyId));
        requireNotArchived(p);
        Map<String, Object> before = com.nforce.onehr.service.revert.PolicyRevertHandler.archiveState(p);
        p.setArchivedAt(Instant.now());
        p.setArchivedBy(actorId);
        p.setArchiveReason(reason == null || reason.isBlank() ? null : reason.trim());
        p.setActive(false);
        p = policyRepo.save(p);
        audit(actorId, "POLICY_ARCHIVED", p, before, Map.of("archived", true, "reason", String.valueOf(p.getArchiveReason())));
        journal(actorId, com.nforce.onehr.service.revert.PolicyRevertHandler.ARCHIVED, p, p.getTitle() + " (v" + p.getVersion() + ") deleted (archived)",
                before, com.nforce.onehr.service.revert.PolicyRevertHandler.archiveState(p));
    }

    // ── HR/SA: archived (deleted) policies ──

    @Transactional(readOnly = true)
    public List<PolicyResponse> listArchived(String actorEmail) {
        requireAuthority(actorEmail, "policies:VIEW:ALL");
        return policyRepo.findArchivedListItems().stream()
                .map(p -> PolicyResponse.from(p, null, null))
                .collect(Collectors.toList());
    }

    // ── HR/SA: acknowledgment status for a policy ──

    @Transactional(readOnly = true)
    public List<PolicyAcknowledgmentResponse> listAcknowledgments(String actorEmail, Long policyId) {
        requireAuthority(actorEmail, "policies:VIEW:ALL");
        Set<UUID> adminIds = userRepo.findAdminUserIds();
        List<PolicyAcknowledgment> acks = ackRepo.findByPolicyIdOrderByAcknowledgedAtDesc(policyId).stream()
                .filter(a -> !adminIds.contains(a.getEmployeeUserId()))
                .collect(Collectors.toList());
        Set<UUID> ids = acks.stream().map(PolicyAcknowledgment::getEmployeeUserId).collect(Collectors.toSet());
        Map<UUID, String> names = ids.isEmpty() ? Collections.emptyMap()
                : employeeRepo.findNamesByUserIds(ids).stream()
                        .collect(Collectors.toMap(r -> (UUID) r[0], r -> (String) r[1]));
        return acks.stream()
                .map(a -> PolicyAcknowledgmentResponse.from(a, names.get(a.getEmployeeUserId())))
                .collect(Collectors.toList());
    }

    // ── HR/SA: global pending ack count ──

    @Transactional(readOnly = true)
    public long countAllPendingRequired() {
        return ackRepo.countAllPendingRequired();
    }

    // ── HR/SA: reset acknowledgment ──

    @Transactional
    public void resetAcknowledgment(String actorEmail, Long policyId, UUID employeeUserId) {
        requireAuthority(actorEmail, "policies:EDIT:ALL");
        PolicyAcknowledgment ack = ackRepo.findByPolicyIdAndEmployeeUserId(policyId, employeeUserId)
                .orElseThrow(() -> new NoSuchElementException("Acknowledgment not found"));
        Instant was = ack.getAcknowledgedAt();
        ack.setAcknowledgedAt(null);
        ackRepo.save(ack);
        UUID actorId = requireUser(actorEmail).getId();
        audit(actorId, "POLICY_ACKNOWLEDGMENT_RESET", ack.getPolicy(), Map.of("employeeUserId", employeeUserId.toString(),
                "acknowledgedAt", String.valueOf(was)), Map.of("employeeUserId", employeeUserId.toString(), "acknowledgedAt", "null"));
    }

    // ── HR/SA: remind employee about pending policy ──

    @Transactional
    public void remindEmployee(String actorEmail, Long policyId, UUID employeeUserId) {
        requireAuthority(actorEmail, "policies:EDIT:ALL");
        Policy p = policyRepo.findById(policyId)
                .orElseThrow(() -> new NoSuchElementException("Policy not found: " + policyId));
        notificationService.send(employeeUserId, "POLICY_REMINDER",
                "Policy Reminder: " + p.getTitle(),
                "Please review and acknowledge version " + p.getVersion() + " of this policy.",
                POLICIES_TAB_LINK);
    }

    // ── Helpers ──

    private static void requireNotArchived(Policy p) {
        if (p.getArchivedAt() != null) throw new NoSuchElementException("Policy not found: " + p.getId());
    }

    /** Written after commit, so a change that rolls back leaves no success row. */
    private void audit(UUID actorId, String action, Policy p, Map<String, ?> before, Map<String, ?> after) {
        if (auditService == null) return;
        Map<String, Object> b = before == null ? null : new LinkedHashMap<>(before);
        Map<String, Object> a = new LinkedHashMap<>(after);
        a.put("policyId", p.getId());
        a.put("title", p.getTitle());
        String bj = b == null ? null : com.nforce.onehr.service.revert.RevertStates.write(b);
        String aj = com.nforce.onehr.service.revert.RevertStates.write(a);
        AuditService.afterCommit(() -> auditService.log(actorId, action, null, bj, aj));
    }

    /** HR Revert (policies:REVERT): the operation and its exact prior state, in this transaction. */
    private void journal(UUID actorId, String type, Policy p, String summary, Map<String, ?> before, Map<String, ?> after) {
        if (revertJournal == null) return;
        revertJournal.record(com.nforce.onehr.service.revert.RevertJournal.entry("policies", type, "POLICY", p.getId())
                .actor(actorId).summary(summary).before(before).after(after).redoable(true));
    }

    private Set<String> parseAudienceToRoleCodes(String audience) {
        if (audience == null || audience.isBlank()
                || audience.equalsIgnoreCase("ALL")
                || audience.equalsIgnoreCase("All Employees")) {
            return ALL_ROLE_CODES;
        }
        Set<String> codes = Arrays.stream(audience.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .collect(Collectors.toSet());
        return codes.isEmpty() ? ALL_ROLE_CODES : codes;
    }

    private boolean matchesAudience(String audience, Set<String> userRoles) {
        if (audience == null || audience.isBlank()
                || audience.equalsIgnoreCase("ALL")
                || audience.equalsIgnoreCase("All Employees")) {
            return true;
        }
        Set<String> audienceRoles = Arrays.stream(audience.split(","))
                .map(String::trim)
                .collect(Collectors.toSet());
        return audienceRoles.stream().anyMatch(userRoles::contains);
    }

    private User requireUser(String email) {
        return userRepo.findByEmail(email)
                .orElseThrow(() -> new NoSuchElementException("User not found: " + email));
    }

    // Every policies:* authority used here is seeded to exactly HR_ADMIN + SUPER_ADMIN (V225) — the
    // set the old ADMIN_ROLES check named — and matches the endpoint's own @PreAuthorize.
    private void requireAuthority(String email, String authority) {
        if (!effectivePermissionService.hasAuthority(requireUser(email), authority)) {
            throw new AccessDeniedException("Access denied");
        }
    }
}
