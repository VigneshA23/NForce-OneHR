package com.nforce.onehr.service.talent;

import org.springframework.dao.DataIntegrityViolationException;
import com.nforce.onehr.dto.talent.CreateSkillRequestRequest;
import com.nforce.onehr.dto.talent.SkillRequestResponse;
import com.nforce.onehr.entity.*;
import com.nforce.onehr.repository.*;
import com.nforce.onehr.security.ApprovalGuards;
import com.nforce.onehr.service.AuditService;
import com.nforce.onehr.service.AuditSnapshotSerializer;
import com.nforce.onehr.service.NotificationService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Employee Skills tab's "Request new skill" flow, and HR/Super Admin's review queue for it
 * (org.talent.configure). Approving or mapping a request both end the same way — the resulting
 * skill_master row (new, for Approve; existing, for Map) is attached to the REQUESTER's own
 * employee_skills, same as if they'd picked it from the autocomplete themselves — at the lowest
 * active proficiency level by default, since the request flow never asks for one; the employee
 * can change it afterward like any other skill entry.
 */
@Service
@RequiredArgsConstructor
public class SkillRequestService {

    private final SkillRequestRepository skillRequestRepo;
    private final SkillMasterRepository skillMasterRepo;
    private final SkillAliasRepository skillAliasRepo;
    private final SkillTaxonomyRepository taxonomyRepo;
    private final EmployeeSkillRepository employeeSkillRepo;
    private final ProficiencyLevelRepository proficiencyLevelRepo;
    private final EmployeeRepository employeeRepo;
    private final UserRepository userRepository;
    private final AuditService auditService;
    private final AuditSnapshotSerializer auditSnapshot;
    private final NotificationService notificationService;

    @Transactional
    public SkillRequestResponse submit(CreateSkillRequestRequest req, String actorEmail) {
        User actor = requireUser(actorEmail);
        String name = requireName(req.getName());
        assertWorthRequesting(name, actor.getId());
        SkillRequest request = SkillRequest.builder()
                .requestedByUserId(actor.getId())
                .name(name)
                .category(blankToNull(req.getCategory()))
                .note(blankToNull(req.getNote()))
                .build();
        skillRequestRepo.save(request);
        // Self-submitted — intentionally not audit-logged, same convention as
        // LEAVE_REQUEST_SUBMITTED/ASSET_REQUEST_SUBMITTED/EXPENSE_SUBMITTED (see AuditActionCategory).

        // HR has no other way to learn a new request exists short of manually opening the Skill
        // Requests queue — notify every active HR Admin, same pattern as Regularization's
        // *_SUBMITTED notify (Super Admin already has blanket queue visibility, so isn't paged too).
        String requesterName = employeeRepo.findById(actor.getId())
                .map(Employee::getFullName)
                .orElse(actor.getEmail());
        Set<UUID> recipients = userRepository.findActiveHrAdminUserIds();
        recipients.stream().filter(Objects::nonNull).forEach(id -> notificationService.send(id,
                "SKILL_REQUEST_SUBMITTED", "New Skill Request",
                requesterName + " has requested a new skill: " + request.getName() + ".",
                "/talent-performance?tab=settings&sub=requests"));

        return toResponse(request);
    }

    @Transactional(readOnly = true)
    public List<SkillRequestResponse> listMine(String actorEmail) {
        User actor = requireUser(actorEmail);
        return skillRequestRepo.findByRequestedByUserIdOrderByCreatedAtDesc(actor.getId()).stream()
                .map(this::toResponse).collect(Collectors.toList());
    }

    @Transactional(readOnly = true)
    public List<SkillRequestResponse> listPending() {
        return skillRequestRepo.findByStatusOrderByCreatedAtAsc("Pending").stream()
                .map(this::toResponse).collect(Collectors.toList());
    }

    @Transactional
    public SkillRequestResponse approve(UUID requestId, String actorEmail) {
        SkillRequest request = requirePendingRequest(requestId);
        assertNotOwnRequest(request, actorEmail);
        assertNotListedYet(request.getName());
        SkillMaster skill = SkillMaster.builder().name(request.getName()).category(request.getCategory()).build();
        try {
            skillMasterRepo.saveAndFlush(skill);
        } catch (DataIntegrityViolationException e) { // added by someone else at the same moment
            throw new IllegalStateException(alreadyListed(request.getName(), request.getName()));
        }
        linkTaxonomy(skill);
        attachSkillToRequester(request, skill);
        return resolveRequest(request, "Approved", skill.getId(), actorEmail, "SKILL_REQUEST_APPROVED");
    }

    @Transactional
    public SkillRequestResponse mapToExisting(UUID requestId, UUID existingSkillId, String actorEmail) {
        SkillRequest request = requirePendingRequest(requestId);
        assertNotOwnRequest(request, actorEmail);
        SkillMaster skill = skillMasterRepo.findById(existingSkillId)
                .orElseThrow(() -> new NoSuchElementException("Skill not found: " + existingSkillId));
        attachSkillToRequester(request, skill);
        return resolveRequest(request, "Mapped", skill.getId(), actorEmail, "SKILL_REQUEST_MAPPED");
    }

    @Transactional
    public SkillRequestResponse reject(UUID requestId, String actorEmail) {
        SkillRequest request = requirePendingRequest(requestId);
        assertNotOwnRequest(request, actorEmail);
        return resolveRequest(request, "Rejected", null, actorEmail, "SKILL_REQUEST_REJECTED");
    }

    // ── Helpers ──

    /** The skill on the list under this name or a known alternate spelling, active or not; null when there is none. */
    private SkillMaster findListed(String name) {
        return skillMasterRepo.findFirstByNameIgnoreCase(name)
                .or(() -> skillAliasRepo.findByNormalizedAlias(SkillTextNormalizer.normalize(name)).flatMap(a -> skillMasterRepo.findById(a.getSkillId())))
                .orElse(null);
    }

    /**
     * Refuses a request HR could only map or reject: the skill can already be picked, or this employee is already
     * waiting for it. An inactive skill may be requested, because the employee cannot pick it.
     */
    private void assertWorthRequesting(String name, UUID requesterId) {
        SkillMaster existing = findListed(name);
        if (existing != null && existing.isActive()) {
            throw new IllegalArgumentException(inTheList(name, existing.getName()) + ". Search for it in Add Skill.");
        }
        String normalized = SkillTextNormalizer.normalize(name);
        boolean waiting = skillRequestRepo.findByRequestedByUserIdOrderByCreatedAtDesc(requesterId).stream()
                .anyMatch(r -> "Pending".equals(r.getStatus())
                        && (r.getName().equalsIgnoreCase(name)
                            || !normalized.isEmpty() && SkillTextNormalizer.normalize(r.getName()).equals(normalized)));
        if (waiting) {
            throw new IllegalArgumentException("You have already requested \"" + name + "\". HR has not decided yet.");
        }
    }

    /** Approving a name that is already on the list (or a known alternate spelling) would create a duplicate. */
    private void assertNotListedYet(String name) {
        SkillMaster existing = findListed(name);
        if (existing == null) return;
        if (!existing.isActive()) {
            throw new IllegalStateException("\"" + existing.getName() + "\" is already in the skill list but is inactive. Reactivate it, then use Map to existing.");
        }
        throw new IllegalStateException(alreadyListed(name, existing.getName()));
    }

    private static String alreadyListed(String requested, String existing) {
        return inTheList(requested, existing) + ". Use Map to existing to add it to the employee.";
    }

    private static String inTheList(String requested, String existing) {
        return "\"" + requested + "\" is already in the skill list" + (existing.equalsIgnoreCase(requested) ? "" : " as \"" + existing + "\"");
    }

    /** A bench/opportunity skill of the same name that had no counterpart until now is linked to this one. */
    private void linkTaxonomy(SkillMaster skill) {
        taxonomyRepo.findBySkillIgnoreCaseAndSkillMasterIdIsNull(skill.getName()).forEach(t -> {
            t.setSkillMasterId(skill.getId());
            taxonomyRepo.save(t);
        });
    }

    /** A talent_skills:APPROVE holder must not decide their own skill request. */
    private void assertNotOwnRequest(SkillRequest request, String actorEmail) {
        ApprovalGuards.assertNotOwn(requireUser(actorEmail).getId(), request.getRequestedByUserId(), "skill request");
    }

    private void attachSkillToRequester(SkillRequest request, SkillMaster skill) {
        boolean alreadyHasIt = employeeSkillRepo.findByEmployeeUserIdOrderByCreatedAtAsc(request.getRequestedByUserId())
                .stream().anyMatch(s -> skill.getId().equals(s.getSkillId()));
        if (alreadyHasIt) return;
        ProficiencyLevel defaultLevel = proficiencyLevelRepo.findByActiveTrueOrderBySortOrderAsc().stream()
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("No active proficiency levels configured"));
        employeeSkillRepo.save(EmployeeSkill.builder()
                .employeeUserId(request.getRequestedByUserId())
                .skillName(skill.getName())
                .proficiencyLevel(defaultLevel.getName())
                .skillId(skill.getId())
                .proficiencyLevelId(defaultLevel.getId())
                .build());
    }

    private SkillRequestResponse resolveRequest(SkillRequest request, String status, UUID mappedSkillId,
                                                 String actorEmail, String auditAction) {
        User reviewer = requireUser(actorEmail);
        request.setStatus(status);
        request.setMappedToSkillId(mappedSkillId);
        request.setReviewedBy(reviewer.getId());
        request.setReviewedAt(Instant.now());
        skillRequestRepo.save(request);
        auditService.log(reviewer.getId(), auditAction, request.getId(),
                auditSnapshot.toJson(Map.of("status", "Pending")), auditSnapshot.toJson(Map.of("status", status)));
        SkillRequestResponse response = toResponse(request);
        notifyRequester(request, response.getMappedSkillName());
        return response;
    }

    private void notifyRequester(SkillRequest r, String skillName) {
        String title = "Rejected".equals(r.getStatus()) ? "Skill request not approved" : "Skill request approved";
        String message = switch (r.getStatus()) {
            case "Rejected" -> "Your request to add the skill \"" + r.getName() + "\" was not approved.";
            case "Mapped" -> "Your request for \"" + r.getName() + "\" was matched to the existing skill \"" + skillName
                    + "\", which is now in your skills. Check the proficiency level and change it if needed.";
            default -> "\"" + r.getName() + "\" was approved and is now in your skills. Check the proficiency level and change it if needed.";
        };
        notificationService.send(r.getRequestedByUserId(), "SKILL_REQUEST_" + r.getStatus().toUpperCase(java.util.Locale.ROOT), title, message, "/my-skills");
    }

    private SkillRequestResponse toResponse(SkillRequest r) {
        String requesterName = employeeRepo.findById(r.getRequestedByUserId())
                .map(Employee::getFullName)
                .orElseGet(() -> userRepository.findById(r.getRequestedByUserId()).map(User::getEmail).orElse("Unknown"));
        String mappedSkillName = r.getMappedToSkillId() == null ? null
                : skillMasterRepo.findById(r.getMappedToSkillId()).map(SkillMaster::getName).orElse(null);
        return SkillRequestResponse.from(r, requesterName, mappedSkillName);
    }

    private SkillRequest requirePendingRequest(UUID id) {
        SkillRequest request = skillRequestRepo.findById(id)
                .orElseThrow(() -> new NoSuchElementException("Skill request not found: " + id));
        if (!"Pending".equals(request.getStatus())) {
            throw new IllegalStateException("This request has already been reviewed (" + request.getStatus() + ")");
        }
        return request;
    }

    private static String requireName(String raw) {
        String name = raw == null ? "" : raw.trim().replaceAll("\\s+", " ");
        if (name.isEmpty()) throw new IllegalArgumentException("Skill name is required");
        if (name.length() > 100) throw new IllegalArgumentException("Skill name must be at most 100 characters");
        return name;
    }

    private static String blankToNull(String raw) {
        if (raw == null) return null;
        String trimmed = raw.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private User requireUser(String email) {
        return userRepository.findByEmail(email)
                .orElseThrow(() -> new IllegalStateException("User not found: " + email));
    }
}
