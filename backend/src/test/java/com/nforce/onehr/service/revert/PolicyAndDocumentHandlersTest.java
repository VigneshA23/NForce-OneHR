package com.nforce.onehr.service.revert;

import com.nforce.onehr.dto.doc.UpdatePolicyRequest;
import com.nforce.onehr.entity.*;
import com.nforce.onehr.repository.*;
import com.nforce.onehr.security.SeedMatrix;
import com.nforce.onehr.service.AuditService;
import com.nforce.onehr.service.NotificationService;
import com.nforce.onehr.service.PolicyService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;
import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** D7 (policy delete archives), the policy journal hooks, and the Policy and Document revert handlers. */
class PolicyAndDocumentHandlersTest {

    private final PolicyRepository policies = mock(PolicyRepository.class);
    private final PolicyAcknowledgmentRepository acks = mock(PolicyAcknowledgmentRepository.class);
    private final EmployeeDocumentRepository docs = mock(EmployeeDocumentRepository.class);
    private final UserRepository users = mock(UserRepository.class);
    private final AuditService audit = mock(AuditService.class);
    private final RevertJournal journal = mock(RevertJournal.class);

    private final PolicyRevertHandler policy = new PolicyRevertHandler(policies, acks, audit);
    private final DocumentRevertHandler document = new DocumentRevertHandler(docs, audit);

    private final User hr = User.builder().id(UUID.randomUUID()).email("hr@x.test")
            .roles(new HashSet<>(Set.of(Role.builder().id(3).code("HR_ADMIN").displayName("HR").build()))).build();
    private final UUID publisher = UUID.randomUUID();
    private final UUID emp = UUID.randomUUID();

    private RevertContext ctx(RevertKind kind) {
        return new RevertContext(hr, "Deleted the wrong policy by mistake", kind, Instant.now());
    }

    private RevertableOperation op(String module, String type, Object target, Map<String, ?> before, Map<String, ?> after) {
        return RevertableOperation.builder().id(UUID.randomUUID()).module(module).operationType(type)
                .targetType("X").targetId(target.toString()).subjectUserId(emp).actorId(publisher)
                .performedAt(Instant.now()).beforeState(RevertStates.write(before)).afterState(RevertStates.write(after))
                .redoable(true).status(RevertableOperation.ACTIVE).version(0L).build();
    }

    private Policy policy(long id, String title, boolean active) {
        Policy p = Policy.builder().id(id).title(title).version("1.0").description("d").audience("All Employees")
                .publishedBy(publisher).active(active).build();
        when(policies.findById(id)).thenReturn(Optional.of(p));
        when(policies.findLockedById(id)).thenReturn(Optional.of(p));
        return p;
    }

    private PolicyService policyService() {
        when(users.findByEmail(hr.getEmail())).thenReturn(Optional.of(hr));
        PolicyService s = new PolicyService(policies, acks, users, mock(EmployeeRepository.class), mock(NotificationService.class),
                SeedMatrix.permissionService());
        ReflectionTestUtils.setField(s, "auditService", audit);
        ReflectionTestUtils.setField(s, "revertJournal", journal);
        return s;
    }

    private RevertJournal.Entry journaled() {
        ArgumentCaptor<RevertJournal.Entry> c = ArgumentCaptor.forClass(RevertJournal.Entry.class);
        verify(journal).record(c.capture());
        return c.getValue();
    }

    // ── PolicyService: delete archives; edits are journaled ─────────────────────────────────────

    @Test
    void deletePolicy_archivesInsteadOfDeleting_keepsAcknowledgments_audits_andJournals() {
        Policy p = policy(7L, "Leave Policy", true);
        when(policies.save(any(Policy.class))).thenAnswer(i -> i.getArgument(0));

        policyService().deletePolicy(hr.getEmail(), 7L, "Superseded by handbook");

        assertThat(p.getArchivedAt()).isNotNull();
        assertThat(p.getArchivedBy()).isEqualTo(hr.getId());
        assertThat(p.getArchiveReason()).isEqualTo("Superseded by handbook");
        assertThat(p.isActive()).isFalse();
        verify(policies, never()).delete(any());
        verify(policies, never()).deleteById(any());
        verify(acks, never()).deleteByPolicyId(any());
        verify(audit).log(eq(hr.getId()), eq("POLICY_ARCHIVED"), isNull(), contains("\"active\":true"), contains("Superseded"));
        RevertJournal.Entry e = journaled();
        assertThat(e.operationType()).isEqualTo(PolicyRevertHandler.ARCHIVED);
        assertThat(e.targetId()).isEqualTo("7");
    }

    @Test
    void anArchivedPolicy_cannotBeEditedOrDeletedAgain() {
        Policy p = policy(7L, "Leave Policy", false);
        p.setArchivedAt(Instant.now());
        PolicyService s = policyService();
        UpdatePolicyRequest req = new UpdatePolicyRequest();
        req.setTitle("x");
        org.junit.jupiter.api.Assertions.assertThrows(NoSuchElementException.class, () -> s.editPolicy(hr.getEmail(), 7L, req));
        org.junit.jupiter.api.Assertions.assertThrows(NoSuchElementException.class, () -> s.deletePolicy(hr.getEmail(), 7L));
    }

    @Test
    void editPolicy_journalsOnlyTheChangedFields_andANoOpEditIsNotJournaled() {
        policy(7L, "Leave Policy", true);
        when(policies.save(any(Policy.class))).thenAnswer(i -> i.getArgument(0));
        PolicyService s = policyService();
        UpdatePolicyRequest req = new UpdatePolicyRequest();
        req.setTitle("Leave Policy");          // unchanged
        req.setAudience("MANAGER");
        s.editPolicy(hr.getEmail(), 7L, req);
        RevertJournal.Entry e = journaled();
        assertThat(e.operationType()).isEqualTo(PolicyRevertHandler.EDITED);
        verify(audit).log(eq(hr.getId()), eq("POLICY_EDITED"), isNull(), eq("{\"audience\":\"All Employees\"}"), contains("MANAGER"));

        reset(journal);
        s.editPolicy(hr.getEmail(), 7L, req);   // same values again
        verify(journal, never()).record(any());
    }

    // ── PolicyRevertHandler ──────────────────────────────────────────────────────────────────────

    @Test
    void unarchive_restoresThePolicyAsActive_andRedoArchivesItAgain() {
        Policy p = policy(7L, "Leave Policy", true);
        Map<String, Object> before = PolicyRevertHandler.archiveState(p);
        p.setArchivedAt(Instant.now());
        p.setActive(false);
        RevertableOperation op = op("policies", PolicyRevertHandler.ARCHIVED, 7L, before, PolicyRevertHandler.archiveState(p));
        when(policies.findByTitleOrderByPublishedAtDesc("Leave Policy")).thenReturn(List.of(p));

        assertThat(RevertStates.differingFields(RevertStates.read(op.getAfterState()), policy.currentState(op, true))).isEmpty();
        RevertAssessment a = policy.assess(op, RevertKind.REVERT, policy.currentState(op, false));
        assertThat(a.blockers()).isEmpty();
        assertThat(a.notes()).anyMatch(n -> n.contains("acknowledgments"));

        policy.revert(op, ctx(RevertKind.REVERT));
        assertThat(p.getArchivedAt()).isNull();
        assertThat(p.isActive()).isTrue();
        verify(audit).log(eq(hr.getId()), eq("POLICY_REVERTED"), isNull(), any(), contains("wrong policy"));

        policy.redo(op, ctx(RevertKind.REDO));
        assertThat(p.getArchivedAt()).isNotNull();
        assertThat(p.isActive()).isFalse();
    }

    @Test
    void unarchive_isBlockedWhenAnotherActivePolicyHasTheSameTitle() {
        Policy p = policy(7L, "Leave Policy", false);
        p.setArchivedAt(Instant.now());
        Policy other = policy(9L, "Leave Policy", true);
        other.setVersion("2.0");
        when(policies.findByTitleOrderByPublishedAtDesc("Leave Policy")).thenReturn(List.of(other, p));
        RevertableOperation op = op("policies", PolicyRevertHandler.ARCHIVED, 7L,
                RevertStates.state("archived", false, "active", true), PolicyRevertHandler.archiveState(p));
        assertThat(policy.assess(op, RevertKind.REVERT, policy.currentState(op, false)).blockers())
                .anyMatch(b -> b.contains("Another active policy") && b.contains("2.0"));
    }

    @Test
    void versionRevert_makesThePreviousVersionCurrentAgain_andIsBlockedByANewerVersion() {
        Policy v1 = policy(1L, "Leave Policy", false);
        Policy v2 = policy(2L, "Leave Policy", true);
        v2.setPreviousVersionId(1L);
        v2.setVersion("2.0");
        when(policies.findByPreviousVersionId(2L)).thenReturn(Optional.empty());
        when(policies.findByTitleOrderByPublishedAtDesc("Leave Policy")).thenReturn(List.of(v2, v1));
        RevertableOperation op = op("policies", PolicyRevertHandler.VERSION_PUBLISHED, 2L,
                RevertStates.state("active", false, "previousActive", true), PolicyRevertHandler.versionState(v2, v1));
        Instant v1Published = v1.getPublishedAt();

        assertThat(RevertStates.differingFields(RevertStates.read(op.getAfterState()), policy.currentState(op, false))).isEmpty();
        RevertAssessment a = policy.assess(op, RevertKind.REVERT, policy.currentState(op, false));
        assertThat(a.blockers()).isEmpty();
        assertThat(a.notes()).anyMatch(n -> n.contains("original publish date"));

        policy.revert(op, ctx(RevertKind.REVERT));
        assertThat(v2.isActive()).isFalse();
        assertThat(v1.isActive()).isTrue();
        assertThat(v1.getPublishedAt()).isEqualTo(v1Published);
        verify(acks, never()).deleteByPolicyId(any());

        // ack holders of the version that is current again are told, once each
        UUID e1 = UUID.randomUUID();
        when(acks.findByPolicyIdOrderByAcknowledgedAtDesc(1L)).thenReturn(List.of(
                PolicyAcknowledgment.builder().employeeUserId(e1).build(), PolicyAcknowledgment.builder().employeeUserId(publisher).build()));
        assertThat(policy.recipients(op, RevertKind.REVERT)).containsExactly(publisher, e1);

        policy.redo(op, ctx(RevertKind.REDO));
        assertThat(v2.isActive()).isTrue();
        assertThat(v1.isActive()).isFalse();

        when(policies.findByPreviousVersionId(2L)).thenReturn(Optional.of(Policy.builder().id(3L).version("3.0").build()));
        assertThat(policy.assess(op, RevertKind.REVERT, policy.currentState(op, false)).blockers())
                .anyMatch(b -> b.contains("3.0"));
    }

    @Test
    void editRevert_restoresOnlyTheRecordedFields_andIsBlockedOnceArchived() {
        Policy p = policy(7L, "Leave Policy", true);
        p.setAudience("MANAGER");
        p.setDescription("edited later, kept");
        RevertableOperation op = op("policies", PolicyRevertHandler.EDITED, 7L,
                Map.of("audience", "All Employees"), Map.of("audience", "MANAGER"));
        assertThat(policy.currentState(op, false)).containsOnlyKeys("audience");
        policy.revert(op, ctx(RevertKind.REVERT));
        assertThat(p.getAudience()).isEqualTo("All Employees");
        assertThat(p.getDescription()).isEqualTo("edited later, kept");

        p.setArchivedAt(Instant.now());
        assertThat(policy.assess(op, RevertKind.REDO, policy.currentState(op, false)).blockers())
                .anyMatch(b -> b.contains("deleted since"));
    }

    // ── DocumentRevertHandler ────────────────────────────────────────────────────────────────────

    private EmployeeDocument doc(String status, int version, UUID previous, boolean superseded) {
        EmployeeDocument d = EmployeeDocument.builder().id(UUID.randomUUID()).employeeUserId(emp)
                .documentType(DocumentType.builder().id(1).name("Passport").build())
                .status(status).versionNumber(version).previousVersionId(previous).superseded(superseded).build();
        when(docs.findById(d.getId())).thenReturn(Optional.of(d));
        when(docs.findLockedById(d.getId())).thenReturn(Optional.of(d));
        return d;
    }

    @Test
    void decisionRevert_putsTheDocumentBackToPending_andRedoAppliesTheDecisionAgain() {
        EmployeeDocument d = doc("PENDING_VERIFICATION", 1, null, false);
        Map<String, Object> before = DocumentRevertHandler.decisionState(d);
        d.setStatus("REJECTED");
        d.setVerifiedBy(publisher);
        d.setVerifiedAt(Instant.parse("2026-12-05T08:00:00.123456Z"));
        d.setRejectionReason("Blurry");
        RevertableOperation op = op("documents", DocumentRevertHandler.DECISION, d.getId(), before, DocumentRevertHandler.decisionState(d));
        assertThat(RevertStates.differingFields(RevertStates.read(op.getAfterState()), document.currentState(op, true))).isEmpty();

        document.revert(op, ctx(RevertKind.REVERT));
        assertThat(d.getStatus()).isEqualTo("PENDING_VERIFICATION");
        assertThat(d.getVerifiedBy()).isNull();
        assertThat(d.getRejectionReason()).isNull();
        verify(audit).log(eq(hr.getId()), eq("DOCUMENT_REVERTED"), eq(emp), any(), any());

        document.redo(op, ctx(RevertKind.REDO));
        assertThat(d.getStatus()).isEqualTo("REJECTED");
        assertThat(d.getVerifiedBy()).isEqualTo(publisher);
        assertThat(d.getRejectionReason()).isEqualTo("Blurry");
        assertThat(document.recipients(op, RevertKind.REVERT)).containsExactly(emp, publisher);
    }

    @Test
    void withdrawRevert_isBlockedOnceTheEmployeeUploadedAnotherVersion() {
        EmployeeDocument d = doc("WITHDRAWN", 1, null, true);
        RevertableOperation op = op("documents", DocumentRevertHandler.WITHDRAWN, d.getId(),
                RevertStates.state("status", "PENDING_VERIFICATION", "superseded", false), DocumentRevertHandler.withdrawState(d));
        when(docs.findByEmployeeUserIdAndDocumentTypeIdAndSupersededFalse(emp, 1)).thenReturn(Optional.empty());
        assertThat(document.assess(op, RevertKind.REVERT, document.currentState(op, false)).blockers()).isEmpty();
        document.revert(op, ctx(RevertKind.REVERT));
        assertThat(d.getStatus()).isEqualTo("PENDING_VERIFICATION");
        assertThat(d.isSuperseded()).isFalse();

        EmployeeDocument newer = doc("PENDING_VERIFICATION", 2, null, false);
        d.setStatus("WITHDRAWN");
        d.setSuperseded(true);
        when(docs.findByEmployeeUserIdAndDocumentTypeIdAndSupersededFalse(emp, 1)).thenReturn(Optional.of(newer));
        assertThat(document.assess(op, RevertKind.REVERT, document.currentState(op, false)).blockers())
                .anyMatch(b -> b.contains("version 2"));
    }

    @Test
    void replacementRevert_supersedesTheNewVersionFirst_thenMakesThePreviousCurrent() {
        EmployeeDocument v1 = doc("VERIFIED", 1, null, true);
        EmployeeDocument v2 = doc("PENDING_VERIFICATION", 2, v1.getId(), false);
        Map<String, Object> after = DocumentRevertHandler.replaceState(v2, v1);
        RevertableOperation op = op("documents", DocumentRevertHandler.VERSION_REPLACED, v2.getId(),
                DocumentRevertHandler.replacedBefore(after), after);
        when(docs.findFirstByPreviousVersionId(v2.getId())).thenReturn(Optional.empty());
        RevertAssessment a = document.assess(op, RevertKind.REVERT, document.currentState(op, false));
        assertThat(a.blockers()).isEmpty();
        assertThat(a.target()).containsEntry("status", "WITHDRAWN");

        List<String> order = new ArrayList<>();
        when(docs.saveAndFlush(any(EmployeeDocument.class))).thenAnswer(i -> {
            EmployeeDocument d = i.getArgument(0);
            order.add("v" + d.getVersionNumber() + (d.isSuperseded() ? ":superseded" : ":current"));
            return d;
        });
        document.revert(op, ctx(RevertKind.REVERT));
        assertThat(order).containsExactly("v2:superseded", "v1:current");
        assertThat(v2.getStatus()).isEqualTo("WITHDRAWN");

        order.clear();
        document.redo(op, ctx(RevertKind.REDO));
        assertThat(order).containsExactly("v1:superseded", "v2:current");
        assertThat(v2.getStatus()).isEqualTo("PENDING_VERIFICATION");

        when(docs.findFirstByPreviousVersionId(v2.getId())).thenReturn(Optional.of(EmployeeDocument.builder().versionNumber(3).build()));
        assertThat(document.assess(op, RevertKind.REVERT, document.currentState(op, false)).blockers())
                .anyMatch(b -> b.contains("Version 3"));
    }
}
