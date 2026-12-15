package com.nforce.onehr.service;

import com.nforce.onehr.dto.payroll.LopReversalDtos.*;
import com.nforce.onehr.entity.*;
import com.nforce.onehr.repository.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Corrects LOP deductions from already processed payroll cycles.
 * <ul>
 *   <li>History: every payslip with LOP days in an APPROVED/DISBURSED run, searchable by employee id or name.</li>
 *   <li>Initiate: HR picks a payslip and a number of days; the amount is per-day pay x days and the days may not
 *       exceed the original LOP days still unclaimed by other (non-rejected) requests.</li>
 *   <li>Approve/reject: a different person from the requester decides, with comments; the requester is notified.</li>
 *   <li>Process: an approved reversal is marked processed once the adjustment has been paid.</li>
 * </ul>
 * Every step is appended to {@link LopReversalEvent}; nothing here ever deletes or edits history.
 */
@Service
@RequiredArgsConstructor
public class LopReversalService {

    static final long MAX_DOCUMENT_BYTES = 5L * 1024 * 1024;
    static final int MAX_DOCUMENTS = 5;
    static final Set<String> DOCUMENT_EXTENSIONS = Set.of("pdf", "doc", "docx", "png", "jpg", "jpeg", "xls", "xlsx");
    private static final Set<String> ACTIVE = Set.of(LopReversalRequest.PENDING, LopReversalRequest.APPROVED, LopReversalRequest.PROCESSED);
    private static final Set<String> PROCESSED_RUN = Set.of(PayrollRunStatus.LOCKED);

    private final LopReversalRequestRepository requestRepository;
    private final LopReversalEventRepository eventRepository;
    private final LopReversalDocumentRepository documentRepository;
    private final PayslipRepository payslipRepository;
    private final PayslipLineItemRepository lineItemRepository;
    private final EmployeeRepository employeeRepository;
    private final UserRepository userRepository;
    private final AuditService auditService;
    private final NotificationService notificationService;

    // ================================================================== pure rules (unit-tested)

    /** Pay for one day of this payslip's cycle: prorated earnings divided by the days actually paid. */
    public static BigDecimal perDayAmount(BigDecimal proratedEarnings, BigDecimal ctc, int cycleDays,
                                          int employedDays, BigDecimal lopDays) {
        BigDecimal paidDays = BigDecimal.valueOf(employedDays).subtract(lopDays);
        if (proratedEarnings.signum() > 0 && paidDays.signum() > 0) {
            return proratedEarnings.divide(paidDays, 2, RoundingMode.HALF_UP);
        }
        // Everything was LOP (or no earning was prorated): fall back to CTC / 12 / cycle days.
        return ctc.divide(BigDecimal.valueOf(12L * Math.max(cycleDays, 1)), 2, RoundingMode.HALF_UP);
    }

    public static BigDecimal amountFor(BigDecimal perDay, BigDecimal days) {
        return perDay.multiply(days).setScale(2, RoundingMode.HALF_UP);
    }

    /** Throws unless 0 &lt; days &lt;= reversible. */
    public static void checkDays(BigDecimal days, BigDecimal original, BigDecimal alreadyClaimed) {
        if (days == null || days.signum() <= 0) throw new IllegalArgumentException("Reversal days must be greater than zero");
        if (days.compareTo(original) > 0) {
            throw new IllegalArgumentException("Reversal days (" + days.stripTrailingZeros().toPlainString()
                    + ") cannot exceed the original LOP days (" + original.stripTrailingZeros().toPlainString() + ")");
        }
        BigDecimal reversible = original.subtract(alreadyClaimed);
        if (days.compareTo(reversible) > 0) {
            throw new IllegalArgumentException("Only " + reversible.stripTrailingZeros().toPlainString()
                    + " LOP day(s) are left to reverse for this cycle; the rest is covered by other reversal requests");
        }
    }

    // ================================================================== history

    /** Processed-cycle LOP records, newest first. {@code q} matches employee code or name; {@code month} is any date in the month. */
    @Transactional(readOnly = true)
    public List<HistoricalLopRecord> history(String q, UUID employeeId, LocalDate month) {
        return history(null, q, employeeId, month);
    }

    /** PRK-03: the same history limited to {@code scope} (the employees a payroll run covers); null = everyone. */
    @Transactional(readOnly = true)
    public List<HistoricalLopRecord> history(Collection<UUID> scope, String q, UUID employeeId, LocalDate month) {
        List<Employee> all = employeeRepository.findAllWithDetails();
        Map<UUID, Employee> byId = all.stream().collect(Collectors.toMap(Employee::getUserId, Function.identity(), (a, b) -> a));
        Set<UUID> ids = null;
        if (employeeId != null) {
            ids = Set.of(employeeId);
        } else if (q != null && !q.isBlank()) {
            String needle = q.trim().toLowerCase();
            ids = all.stream().filter(e -> matches(e, needle)).map(Employee::getUserId).collect(Collectors.toSet());
            if (ids.isEmpty()) return List.of();
        }
        if (scope != null) {
            Set<UUID> allowed = new HashSet<>(scope);
            ids = ids == null ? allowed : ids.stream().filter(allowed::contains).collect(Collectors.toSet());
            if (ids.isEmpty()) return List.of();
        }
        List<Payslip> slips = payslipRepository.findProcessedWithLop(ids != null, ids == null ? List.of(UUID.randomUUID()) : ids);
        LocalDate monthStart = month == null ? null : month.withDayOfMonth(1);
        slips = slips.stream().filter(p -> monthStart == null || monthOf(p).equals(monthStart)).toList();
        Map<UUID, BigDecimal> claimed = claimedDays(slips);
        List<HistoricalLopRecord> out = new ArrayList<>();
        for (Payslip p : slips) {
            BigDecimal perDay = perDay(p);
            BigDecimal done = claimed.getOrDefault(p.getId(), BigDecimal.ZERO);
            Employee e = byId.get(p.getEmployeeId());
            out.add(new HistoricalLopRecord(p.getId(), p.getPayrollRun().getId(), p.getEmployeeId(),
                    e == null ? null : e.getFullName(), e == null ? null : e.getEmployeeCode(), monthOf(p),
                    p.getPayrollRun().getCycleStart(), p.getPayrollRun().getCycleEnd(), p.getLopDays(),
                    amountFor(perDay, p.getLopDays()), perDay, p.getPayrollRun().getStatus(), done,
                    p.getLopDays().subtract(done).max(BigDecimal.ZERO)));
        }
        return out;
    }

    private static boolean matches(Employee e, String needle) {
        return (e.getFullName() != null && e.getFullName().toLowerCase().contains(needle))
                || (e.getEmployeeCode() != null && e.getEmployeeCode().toLowerCase().contains(needle));
    }

    private Map<UUID, BigDecimal> claimedDays(List<Payslip> slips) {
        if (slips.isEmpty()) return Map.of();
        List<UUID> ids = slips.stream().map(Payslip::getId).toList();
        Map<UUID, BigDecimal> m = new HashMap<>();
        for (LopReversalRequest r : requestRepository.findByPayslipIdIn(ids)) {
            if (ACTIVE.contains(r.getStatus())) m.merge(r.getPayslipId(), r.getReversalDays(), BigDecimal::add);
        }
        return m;
    }

    // ================================================================== initiating

    @Transactional(readOnly = true)
    public PreviewResponse preview(UUID payslipId, BigDecimal days) {
        Payslip p = processedPayslip(payslipId);
        BigDecimal claimed = requestRepository.sumDaysByPayslipAndStatusIn(p.getId(), ACTIVE);
        BigDecimal perDay = perDay(p);
        BigDecimal reversible = p.getLopDays().subtract(claimed).max(BigDecimal.ZERO);
        BigDecimal amount = days == null || days.signum() <= 0 ? BigDecimal.ZERO : amountFor(perDay, days);
        return new PreviewResponse(p.getId(), p.getLopDays(), claimed, reversible, days, perDay, amount);
    }

    @Transactional
    public ReversalDetail initiate(InitiateRequest req, List<MultipartFile> files, String actorEmail) {
        User actor = user(actorEmail);
        Payslip p = processedPayslip(req.payslipId());
        List<MultipartFile> docs = files == null ? List.of() : files.stream().filter(f -> f != null && !f.isEmpty()).toList();
        validateDocuments(docs);
        checkDays(req.reversalDays(), p.getLopDays(), requestRepository.sumDaysByPayslipAndStatusIn(p.getId(), ACTIVE));

        BigDecimal perDay = perDay(p);
        BigDecimal days = req.reversalDays().setScale(2, RoundingMode.HALF_UP);
        LopReversalRequest r = requestRepository.save(LopReversalRequest.builder()
                .payslipId(p.getId()).payrollRunId(p.getPayrollRun().getId()).employeeId(p.getEmployeeId())
                .payrollMonth(monthOf(p)).originalLopDays(p.getLopDays()).reversalDays(days)
                .perDayAmount(perDay).reversalAmount(amountFor(perDay, days)).reason(req.reason().trim())
                .status(LopReversalRequest.PENDING).requestedBy(actor.getId()).build());
        for (MultipartFile f : docs) {
            try {
                documentRepository.save(LopReversalDocument.builder().requestId(r.getId()).fileName(safeName(f))
                        .contentType(f.getContentType()).content(f.getBytes()).uploadedBy(actor.getId()).build());
            } catch (IOException e) {
                throw new IllegalStateException("Could not read the uploaded document " + f.getOriginalFilename());
            }
        }
        event(r, LopReversalEvent.INITIATED, actor.getId(), r.getReason(), null);
        auditService.log(actor.getId(), "LOP_REVERSAL_INITIATED", r.getId());
        return detail(r);
    }

    // ================================================================== deciding / processing

    @Transactional
    public ReversalDetail approve(UUID id, String comments, String actorEmail) {
        return decide(id, true, comments, actorEmail);
    }

    @Transactional
    public ReversalDetail reject(UUID id, String comments, String actorEmail) {
        if (comments == null || comments.isBlank()) throw new IllegalArgumentException("Comments are required to reject a reversal");
        return decide(id, false, comments, actorEmail);
    }

    private ReversalDetail decide(UUID id, boolean approve, String comments, String actorEmail) {
        User actor = user(actorEmail);
        LopReversalRequest r = load(id);
        if (!LopReversalRequest.PENDING.equals(r.getStatus())) {
            throw new IllegalStateException("This request is already " + r.getStatus().toLowerCase());
        }
        if (r.getRequestedBy().equals(actor.getId())) {
            throw new IllegalStateException("You cannot decide a reversal you requested yourself");
        }
        String note = comments == null || comments.isBlank() ? null : comments.trim();
        r.setStatus(approve ? LopReversalRequest.APPROVED : LopReversalRequest.REJECTED);
        r.setDecidedBy(actor.getId());
        r.setDecidedAt(java.time.LocalDateTime.now());
        r.setDecisionComments(note);
        requestRepository.save(r);
        event(r, approve ? LopReversalEvent.APPROVED : LopReversalEvent.REJECTED, actor.getId(), null, note);
        auditService.log(actor.getId(), approve ? "LOP_REVERSAL_APPROVED" : "LOP_REVERSAL_REJECTED", r.getId());

        String name = employeeName(r.getEmployeeId());
        notificationService.send(r.getRequestedBy(), approve ? "LOP_REVERSAL_APPROVED" : "LOP_REVERSAL_REJECTED",
                approve ? "LOP reversal approved" : "LOP reversal rejected",
                "Your LOP reversal of " + fmt(r.getReversalDays()) + " day(s) for " + name + " ("
                        + r.getPayrollMonth().getMonth() + " " + r.getPayrollMonth().getYear() + ") was "
                        + (approve ? "approved" : "rejected") + (note == null ? "." : ": " + note),
                "/payroll-lop-reversal");
        return detail(r);
    }

    @Transactional
    public ReversalDetail process(UUID id, String comments, String actorEmail) {
        User actor = user(actorEmail);
        LopReversalRequest r = load(id);
        if (!LopReversalRequest.APPROVED.equals(r.getStatus())) {
            throw new IllegalStateException("Only an approved reversal can be processed");
        }
        r.setStatus(LopReversalRequest.PROCESSED);
        r.setProcessedBy(actor.getId());
        r.setProcessedAt(java.time.LocalDateTime.now());
        r.setProcessingComments(comments == null || comments.isBlank() ? null : comments.trim());
        requestRepository.save(r);
        event(r, LopReversalEvent.PROCESSED, actor.getId(), null, r.getProcessingComments());
        auditService.log(actor.getId(), "LOP_REVERSAL_PROCESSED", r.getId());
        return detail(r);
    }

    // ================================================================== reading

    @Transactional(readOnly = true)
    public List<ReversalSummary> list(UUID employeeId, LocalDate month, String status) {
        String s = status == null || status.isBlank() ? null : status.trim().toUpperCase();
        if (s != null && !Set.of("PENDING", "APPROVED", "REJECTED", "PROCESSED").contains(s)) {
            throw new IllegalArgumentException("Unknown status " + status);
        }
        List<LopReversalRequest> rows = requestRepository.search(employeeId, month == null ? null : month.withDayOfMonth(1), s);
        return summaries(rows);
    }

    @Transactional(readOnly = true)
    public ReversalDetail get(UUID id) {
        return detail(load(id));
    }

    @Transactional(readOnly = true)
    public LopReversalDocument document(UUID requestId, UUID documentId) {
        LopReversalDocument d = documentRepository.findById(documentId).orElseThrow(() -> new NoSuchElementException("Document not found"));
        if (!d.getRequestId().equals(requestId)) throw new NoSuchElementException("Document not found");
        return d;
    }

    // ================================================================== helpers

    private ReversalDetail detail(LopReversalRequest r) {
        Payslip p = payslipRepository.findById(r.getPayslipId()).orElse(null);
        Map<UUID, String> names = names(collectActors(r));
        List<DocumentDto> docs = documentRepository.findByRequestIdOrderByUploadedAtAsc(r.getId()).stream()
                .map(d -> new DocumentDto(d.getId(), d.getFileName(), d.getContentType(), d.getUploadedBy(),
                        names.getOrDefault(d.getUploadedBy(), null), d.getUploadedAt())).toList();
        List<EventDto> events = eventRepository.findByRequestIdOrderByCreatedAtAsc(r.getId()).stream()
                .map(e -> new EventDto(e.getId(), e.getEventType(), e.getActorId(), names.get(e.getActorId()), e.getReason(),
                        e.getComments(), e.getReversalDays(), e.getAdjustmentAmount(), e.getCreatedAt())).toList();
        PayrollRun run = p == null ? null : p.getPayrollRun();
        return new ReversalDetail(summaries(List.of(r)).get(0), r.getPerDayAmount(),
                run == null ? null : run.getCycleStart(), run == null ? null : run.getCycleEnd(),
                names.get(r.getProcessedBy()), r.getProcessedAt(), r.getProcessingComments(), docs, events);
    }

    private Set<UUID> collectActors(LopReversalRequest r) {
        Set<UUID> ids = new HashSet<>();
        ids.add(r.getRequestedBy());
        if (r.getDecidedBy() != null) ids.add(r.getDecidedBy());
        if (r.getProcessedBy() != null) ids.add(r.getProcessedBy());
        eventRepository.findByRequestIdOrderByCreatedAtAsc(r.getId()).forEach(e -> ids.add(e.getActorId()));
        documentRepository.findByRequestIdOrderByUploadedAtAsc(r.getId()).forEach(d -> ids.add(d.getUploadedBy()));
        return ids;
    }

    private List<ReversalSummary> summaries(List<LopReversalRequest> rows) {
        Set<UUID> people = new HashSet<>();
        for (LopReversalRequest r : rows) {
            people.add(r.getEmployeeId());
            people.add(r.getRequestedBy());
            if (r.getDecidedBy() != null) people.add(r.getDecidedBy());
        }
        Map<UUID, String> names = names(people);
        Map<UUID, String> codes = new HashMap<>();
        if (!people.isEmpty()) employeeRepository.findAllById(people).forEach(e -> codes.put(e.getUserId(), e.getEmployeeCode()));
        return rows.stream().map(r -> new ReversalSummary(r.getId(), r.getEmployeeId(), names.get(r.getEmployeeId()),
                codes.get(r.getEmployeeId()), r.getPayrollMonth(), r.getOriginalLopDays(), r.getReversalDays(),
                r.getReversalAmount(), r.getReason(), r.getStatus(), r.getRequestedBy(), names.get(r.getRequestedBy()),
                r.getRequestedAt(), names.get(r.getDecidedBy()), r.getDecidedAt(), r.getDecisionComments())).toList();
    }

    /** Employee full name where there is an employee record, otherwise the account's email. */
    private Map<UUID, String> names(Collection<UUID> ids) {
        Map<UUID, String> m = new HashMap<>();
        if (ids.isEmpty()) return m;
        employeeRepository.findAllById(ids).forEach(e -> m.put(e.getUserId(), e.getFullName()));
        userRepository.findAllById(ids).forEach(u -> m.putIfAbsent(u.getId(), u.getEmail()));
        return m;
    }

    private String employeeName(UUID id) {
        return names(List.of(id)).getOrDefault(id, "the employee");
    }

    private BigDecimal perDay(Payslip p) {
        BigDecimal prorated = lineItemRepository.findByPayslipId(p.getId()).stream()
                .filter(li -> SalaryComponentType.EARNING.equals(li.getComponentType()) && li.isProrated())
                .map(PayslipLineItem::getAmount).reduce(BigDecimal.ZERO, BigDecimal::add);
        return perDayAmount(prorated, p.getCtc(), p.getCycleDays(), p.getEmployedDays(), p.getLopDays());
    }

    private Payslip processedPayslip(UUID payslipId) {
        Payslip p = payslipRepository.findById(payslipId).orElseThrow(() -> new NoSuchElementException("Payslip not found"));
        if (!PROCESSED_RUN.contains(p.getPayrollRun().getStatus())) {
            throw new IllegalStateException("LOP can be reversed only for a payroll cycle that has been processed");
        }
        if (p.getLopDays().signum() <= 0) throw new IllegalStateException("This payslip has no LOP to reverse");
        return p;
    }

    private static LocalDate monthOf(Payslip p) {
        return p.getPayrollRun().getCycleEnd().withDayOfMonth(1);
    }

    private void validateDocuments(List<MultipartFile> docs) {
        if (docs.size() > MAX_DOCUMENTS) throw new IllegalArgumentException("Attach at most " + MAX_DOCUMENTS + " documents");
        for (MultipartFile f : docs) {
            String name = f.getOriginalFilename() == null ? "" : f.getOriginalFilename();
            int dot = name.lastIndexOf('.');
            String ext = dot < 0 ? "" : name.substring(dot + 1).toLowerCase();
            if (!DOCUMENT_EXTENSIONS.contains(ext)) throw new IllegalArgumentException("Unsupported document type: " + name);
            if (f.getSize() > MAX_DOCUMENT_BYTES) throw new IllegalArgumentException(name + " is larger than 5 MB");
        }
    }

    private static String safeName(MultipartFile f) {
        String n = f.getOriginalFilename() == null ? "document" : f.getOriginalFilename().replaceAll("[\\\\/]", "_");
        return n.length() > 200 ? n.substring(n.length() - 200) : n;
    }

    private void event(LopReversalRequest r, String type, UUID actorId, String reason, String comments) {
        eventRepository.save(LopReversalEvent.builder().requestId(r.getId()).eventType(type).actorId(actorId)
                .reason(reason).comments(comments).reversalDays(r.getReversalDays()).adjustmentAmount(r.getReversalAmount()).build());
    }

    private LopReversalRequest load(UUID id) {
        return requestRepository.findById(id).orElseThrow(() -> new NoSuchElementException("Reversal request not found"));
    }

    private User user(String email) {
        return userRepository.findByEmail(email).orElseThrow(() -> new NoSuchElementException("User not found"));
    }

    private static String fmt(BigDecimal d) {
        return d.stripTrailingZeros().toPlainString();
    }
}
