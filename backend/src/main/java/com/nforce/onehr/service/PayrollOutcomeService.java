package com.nforce.onehr.service;

import com.nforce.onehr.dto.payroll.PayrollOutcomeDtos.*;
import com.nforce.onehr.entity.*;
import com.nforce.onehr.repository.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * PRK-07 — Payroll Outcome: after a run is LOCKED, one place to release payslips, send F&F statements, manage payments and see the
 * statutory totals. Everything here requires a LOCKED run. Employees see a payslip in My Finances only once it is released.
 */
@Service
@RequiredArgsConstructor
public class PayrollOutcomeService {

    public static final String BANK_TRANSFER = "BANK_TRANSFER";
    public static final String CHEQUE = "CHEQUE";
    public static final String CASH = "CASH";
    private static final Set<String> MODES = Set.of(BANK_TRANSFER, CHEQUE, CASH);

    private final PayrollRunRepository runRepository;
    private final PayslipRepository payslipRepository;
    private final PayslipLineItemRepository lineItemRepository;
    private final EmployeeRepository employeeRepository;
    private final SalaryHoldRepository salaryHoldRepository;
    private final PayslipService payslipService;
    private final PayslipBulkDownloadRepository bulkDownloadRepository;
    private final ExitFnfRepository fnfRepository;
    private final ExitCaseRepository exitCaseRepository;
    private final ExitDocumentService exitDocumentService;
    private final UserRepository userRepository;
    private final AuditService auditService;
    private final TaxSettingsService taxSettings;

    // ------------------------------------------------------------------ cards

    @Transactional(readOnly = true)
    public Outcome outcome(UUID runId) {
        PayrollRun run = requireLocked(runId);
        List<Payslip> payslips = payslipRepository.findByPayrollRunId(runId);
        Map<UUID, Employee> employees = employeesOf(payslips);
        Set<UUID> held = heldBack(runId, payslips);

        int released = (int) payslips.stream().filter(Payslip::isReleased).count();
        int bank = 0, cheque = 0, cash = 0, paid = 0, toPay = 0;
        for (Payslip p : payslips) {
            if (held.contains(p.getEmployeeId()) || p.getNetPay().signum() <= 0) continue;
            toPay++;
            switch (modeOf(p, employees.get(p.getEmployeeId()))) { case CHEQUE -> cheque++; case CASH -> cash++; default -> bank++; }
            if (p.getPaidAt() != null) paid++;
        }

        // sum of each named line per employee, so "No. of employees" counts only people with an amount
        Map<String, Map<UUID, BigDecimal>> byName = new HashMap<>();
        for (Object[] row : lineItemRepository.findRowsByPayrollRunId(runId)) {
            byName.computeIfAbsent((String) row[2], k -> new HashMap<>()).merge((UUID) row[0], (BigDecimal) row[4], BigDecimal::add);
        }
        return new Outcome(runId, run.getCycleStart(), run.getCycleEnd(),
                new PayslipCard(payslips.size(), released, payslips.size() - released),
                new PayablesCard(toPay, bank, cheque, cash, paid),
                new TdsCard(count(byName, "TDS"), sum(byName, "TDS"), BigDecimal.ZERO, BigDecimal.ZERO),
                share(byName, "PF", "Employer PF"),
                taxSettings.professionalTaxEnabled() ? new TaxCard(count(byName, "Professional Tax"), sum(byName, "Professional Tax")) : null,
                nonZero(share(byName, "ESI", "Employer ESI")),
                nonZero(share(byName, "Labour Welfare Fund", "Employer LWF")));
    }

    // ------------------------------------------------------------------ payslips

    @Transactional(readOnly = true)
    public PayslipList payslipList(UUID runId, EmployeeFilter filter) {
        PayrollRun run = requireLocked(runId);
        List<Payslip> payslips = payslipRepository.findByPayrollRunId(runId);
        Map<UUID, Employee> employees = employeesOf(payslips);
        String month = YearMonth.from(run.getCycleEnd()).toString();
        List<PayslipListRow> rows = payslips.stream().filter(p -> matches(employees.get(p.getEmployeeId()), filter)).map(p -> {
            Employee e = employees.get(p.getEmployeeId());
            return new PayslipListRow(p.getEmployeeId(), e == null ? null : e.getEmployeeCode(), e == null ? "Unknown" : e.getFullName(),
                    e == null || e.getBusinessUnit() == null ? null : e.getBusinessUnit().getName(), e == null || e.getDepartment() == null ? null : e.getDepartment().getName(),
                    null, e == null || e.getLocation() == null ? null : e.getLocation().getName(), month, "Regular", p.isReleased(),
                    p.isReleased() ? p.getReleasedAt() : null, p.getEmailSentAt());
        }).sorted(Comparator.comparing(r -> r.employeeName().toLowerCase())).toList();
        Collection<Employee> es = employees.values();
        return new PayslipList(rows, new PayslipListOptions(
                es.stream().map(Employee::getEmploymentType).filter(Objects::nonNull).distinct().sorted().toList(),
                es.stream().map(Employee::getDesignation).filter(Objects::nonNull).map(Designation::getTitle).distinct().sorted().toList(),
                named(es.stream().map(Employee::getBusinessUnit).filter(Objects::nonNull).map(b -> new NamedId(b.getId(), b.getName()))),
                named(es.stream().map(Employee::getDepartment).filter(Objects::nonNull).map(d -> new NamedId(d.getId(), d.getName()))),
                named(es.stream().map(Employee::getLocation).filter(Objects::nonNull).map(l -> new NamedId(l.getId(), l.getName())))));
    }

    @Transactional
    public ActionResult release(UUID runId, List<UUID> employeeIds, String actorEmail) {
        requireLocked(runId);
        UUID actor = actorId(actorEmail);
        LocalDateTime now = LocalDateTime.now();
        int done = 0;
        for (Payslip p : selected(runId, employeeIds)) {
            if (p.isReleased()) continue;
            p.setReleased(true);
            p.setReleasedAt(now);
            p.setReleasedBy(actor);
            payslipRepository.save(p);
            done++;
        }
        auditService.log(actor, "PAYROLL_PAYSLIPS_RELEASED", runId, null, "{\"released\":" + done + "}");
        return new ActionResult(done, employeeIds.size() - done, done + " payslip(s) released");
    }

    /** Hides a payslip, including one that was already released. */
    @Transactional
    public ActionResult holdBack(UUID runId, List<UUID> employeeIds, String actorEmail) {
        requireLocked(runId);
        UUID actor = actorId(actorEmail);
        int done = 0;
        for (Payslip p : selected(runId, employeeIds)) {
            if (!p.isReleased()) continue;
            p.setReleased(false);
            p.setReleasedAt(null);
            p.setReleasedBy(null);
            payslipRepository.save(p);
            done++;
        }
        auditService.log(actor, "PAYROLL_PAYSLIPS_HELD_BACK", runId, null, "{\"heldBack\":" + done + "}");
        return new ActionResult(done, employeeIds.size() - done, done + " payslip(s) held back");
    }

    /** Emails each selected payslip; one bad address never stops the rest. */
    @Transactional
    public ActionResult sendPayslipEmails(UUID runId, List<UUID> employeeIds, String actorEmail) {
        PayrollRun run = requireLocked(runId);
        String period = YearMonth.from(run.getCycleEnd()).toString();
        int done = 0, failed = 0;
        for (Payslip p : selected(runId, employeeIds)) {
            try {
                if (payslipService.sendPayslipEmail(actorEmail, p.getEmployeeId(), period)) {
                    p.setEmailSentAt(LocalDateTime.now());
                    payslipRepository.save(p);
                    done++;
                } else failed++;
            } catch (Exception e) {
                failed++;
            }
        }
        return new ActionResult(done, failed, done + " sent" + (failed > 0 ? ", " + failed + " could not be sent (no email address or send failed)" : ""));
    }

    /** Zips the selected payslips and logs the download so it can be fetched again. */
    @Transactional
    public PayslipService.PayslipFile downloadPayslips(UUID runId, List<UUID> employeeIds, String actorEmail) {
        PayrollRun run = requireLocked(runId);
        List<UUID> ids = selected(runId, employeeIds).stream().map(Payslip::getEmployeeId).toList();
        if (ids.isEmpty()) throw new IllegalArgumentException("Select at least one payslip");
        String period = YearMonth.from(run.getCycleEnd()).toString();
        PayslipService.PayslipFile file = zip(ids, period, actorEmail);
        bulkDownloadRepository.save(PayslipBulkDownload.builder().payrollRunId(runId).requestedBy(actorId(actorEmail)).requestedAt(LocalDateTime.now())
                .fileCount(ids.size()).fileName(file.fileName()).employeeIds(ids.stream().map(UUID::toString).collect(Collectors.joining(","))).build());
        return file;
    }

    @Transactional(readOnly = true)
    public List<BulkDownloadRow> bulkDownloads(UUID runId) {
        requireLocked(runId);
        List<PayslipBulkDownload> all = bulkDownloadRepository.findByPayrollRunIdOrderByRequestedAtDesc(runId);
        Map<UUID, String> names = new HashMap<>();
        for (PayslipBulkDownload d : all) names.computeIfAbsent(d.getRequestedBy(), this::nameOf);
        return all.stream().map(d -> new BulkDownloadRow(d.getId(), names.get(d.getRequestedBy()), d.getRequestedAt(), d.getFileCount(), d.getFileName())).toList();
    }

    /** The same archive again (rebuilt from the payslips as they are now). */
    @Transactional(readOnly = true)
    public PayslipService.PayslipFile redownload(UUID runId, UUID downloadId, String actorEmail) {
        PayrollRun run = requireLocked(runId);
        PayslipBulkDownload d = bulkDownloadRepository.findById(downloadId).filter(x -> x.getPayrollRunId().equals(runId))
                .orElseThrow(() -> new NoSuchElementException("Download not found"));
        List<UUID> ids = Arrays.stream(d.getEmployeeIds().split(",")).filter(s -> !s.isBlank()).map(UUID::fromString).toList();
        return zip(ids, YearMonth.from(run.getCycleEnd()).toString(), actorEmail);
    }

    // ------------------------------------------------------------------ F&F statements

    /** Finalised F&F settlements that were paid through this run. */
    @Transactional(readOnly = true)
    public List<FnfRow> fnfStatements(UUID runId) {
        requireLocked(runId);
        List<ExitFnf> fnfs = fnfRepository.findByPayrollRunId(runId);
        Map<UUID, ExitCase> cases = exitCaseRepository.findAllById(fnfs.stream().map(ExitFnf::getCaseId).toList()).stream().collect(Collectors.toMap(ExitCase::getId, Function.identity()));
        Map<UUID, Employee> employees = employeeRepository.findAllById(cases.values().stream().map(ExitCase::getEmployeeUserId).toList()).stream()
                .collect(Collectors.toMap(Employee::getUserId, Function.identity(), (a, b) -> a));
        List<FnfRow> rows = new ArrayList<>();
        for (ExitFnf f : fnfs) {
            ExitCase c = cases.get(f.getCaseId());
            if (c == null) continue;
            Employee e = employees.get(c.getEmployeeUserId());
            rows.add(new FnfRow(c.getId(), c.getEmployeeUserId(), e == null ? null : e.getEmployeeCode(), e == null ? "Unknown" : e.getFullName(),
                    e == null || e.getBusinessUnit() == null ? null : e.getBusinessUnit().getName(), e == null || e.getDepartment() == null ? null : e.getDepartment().getName(),
                    e == null || e.getLocation() == null ? null : e.getLocation().getName(),
                    c.getFinalLwd() != null ? c.getFinalLwd() : e == null ? null : e.getLastWorkingDay(), f.getNetAmount(), exitDocumentService.fnfEmailedAt(c.getId())));
        }
        rows.sort(Comparator.comparing(r -> r.employeeName().toLowerCase()));
        return rows;
    }

    @Transactional
    public ActionResult sendFnfStatements(UUID runId, List<UUID> caseIds) {
        requireLocked(runId);
        Set<UUID> ofRun = fnfRepository.findByPayrollRunId(runId).stream().map(ExitFnf::getCaseId).collect(Collectors.toSet());
        int done = 0, failed = 0;
        for (UUID caseId : caseIds) {
            if (!ofRun.contains(caseId)) { failed++; continue; }
            try {
                if (exitDocumentService.emailFnfStatement(caseId)) done++; else failed++;
            } catch (Exception e) {
                failed++;
            }
        }
        return new ActionResult(done, failed, done + " sent" + (failed > 0 ? ", " + failed + " could not be sent (no statement or no personal email on file)" : ""));
    }

    // ------------------------------------------------------------------ payments

    @Transactional(readOnly = true)
    public Payments payments(UUID runId) {
        requireLocked(runId);
        List<Payslip> payslips = payslipRepository.findByPayrollRunId(runId);
        Map<UUID, Employee> employees = employeesOf(payslips);
        Set<UUID> held = heldBack(runId, payslips);
        List<PaymentRow> rows = new ArrayList<>();
        for (Payslip p : payslips) {
            if (held.contains(p.getEmployeeId()) || p.getNetPay().signum() <= 0) continue;
            Employee e = employees.get(p.getEmployeeId());
            String acct = e == null ? null : e.getBankAccountNumber();
            rows.add(new PaymentRow(p.getEmployeeId(), e == null ? null : e.getEmployeeCode(), e == null ? "Unknown" : e.getFullName(), p.getNetPay(),
                    modeOf(p, e), p.getPaymentMode() == null, e == null ? null : e.getBankName(),
                    acct == null || acct.length() < 4 ? acct : acct.substring(acct.length() - 4), p.getPaidAt() != null, p.getPaidAt()));
        }
        rows.sort(Comparator.comparing((PaymentRow r) -> r.mode()).thenComparing(r -> r.employeeName().toLowerCase()));
        return new Payments(rows, held.size());
    }

    @Transactional
    public ActionResult setPaymentMode(UUID runId, List<UUID> employeeIds, String mode, String actorEmail) {
        requireLocked(runId);
        if (mode == null || !MODES.contains(mode)) throw new IllegalArgumentException("Payment mode must be BANK_TRANSFER, CHEQUE or CASH");
        int done = 0;
        for (Payslip p : selected(runId, employeeIds)) {
            if (p.getPaidAt() != null) continue; // already paid: the mode is a record of how
            p.setPaymentMode(mode);
            payslipRepository.save(p);
            done++;
        }
        return new ActionResult(done, employeeIds.size() - done, done + " employee(s) set to " + mode.toLowerCase().replace('_', ' '));
    }

    /** Marks the selected employees as paid. Employees on a payout hold are left out until the hold is released. */
    @Transactional
    public ActionResult markPaid(UUID runId, List<UUID> employeeIds, String actorEmail) {
        requireLocked(runId);
        UUID actor = actorId(actorEmail);
        List<Payslip> all = payslipRepository.findByPayrollRunId(runId);
        Set<UUID> held = heldBack(runId, all);
        LocalDateTime now = LocalDateTime.now();
        int done = 0;
        for (Payslip p : selected(runId, employeeIds)) {
            if (held.contains(p.getEmployeeId()) || p.getPaidAt() != null) continue;
            p.setPaidAt(now);
            p.setPaidBy(actor);
            payslipRepository.save(p);
            done++;
        }
        auditService.log(actor, "PAYROLL_MARKED_PAID", runId, null, "{\"paid\":" + done + "}");
        return new ActionResult(done, employeeIds.size() - done, done + " employee(s) marked as paid");
    }

    // ------------------------------------------------------------------ helpers

    /** Effective payment mode: the one set by HR, else bank transfer when bank details are on file, else cash. */
    static String modeOf(Payslip p, Employee e) {
        if (p.getPaymentMode() != null) return p.getPaymentMode();
        boolean hasBank = e != null && e.getBankAccountNumber() != null && !e.getBankAccountNumber().isBlank() && e.getBankIfsc() != null && !e.getBankIfsc().isBlank();
        return hasBank ? BANK_TRANSFER : CASH;
    }

    static boolean matches(Employee e, EmployeeFilter f) {
        if (f == null) return true;
        if (e == null) return false;
        if (f.workerType() != null && !f.workerType().isBlank() && !f.workerType().equals(e.getEmploymentType())) return false;
        if (f.jobTitle() != null && !f.jobTitle().isBlank() && (e.getDesignation() == null || !f.jobTitle().equals(e.getDesignation().getTitle()))) return false;
        if (f.businessUnitId() != null && (e.getBusinessUnit() == null || !f.businessUnitId().equals(e.getBusinessUnit().getId()))) return false;
        if (f.departmentId() != null && (e.getDepartment() == null || !f.departmentId().equals(e.getDepartment().getId()))) return false;
        if (f.locationId() != null && (e.getLocation() == null || !f.locationId().equals(e.getLocation().getId()))) return false;
        if (f.q() != null && !f.q().isBlank()) {
            String q = f.q().trim().toLowerCase();
            return (e.getFullName() != null && e.getFullName().toLowerCase().contains(q)) || (e.getEmployeeCode() != null && e.getEmployeeCode().toLowerCase().contains(q));
        }
        return true;
    }

    private static int count(Map<String, Map<UUID, BigDecimal>> byName, String name) {
        return (int) byName.getOrDefault(name, Map.of()).values().stream().filter(v -> v.signum() != 0).count();
    }

    private static BigDecimal sum(Map<String, Map<UUID, BigDecimal>> byName, String name) {
        return byName.getOrDefault(name, Map.of()).values().stream().reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private static ShareCard share(Map<String, Map<UUID, BigDecimal>> byName, String employeeLine, String employerLine) {
        Set<UUID> people = new HashSet<>();
        byName.getOrDefault(employeeLine, Map.of()).forEach((id, v) -> { if (v.signum() != 0) people.add(id); });
        byName.getOrDefault(employerLine, Map.of()).forEach((id, v) -> { if (v.signum() != 0) people.add(id); });
        return new ShareCard(people.size(), sum(byName, employeeLine), sum(byName, employerLine));
    }

    private static ShareCard nonZero(ShareCard c) {
        return c.employeeShare().signum() == 0 && c.employerShare().signum() == 0 ? null : c;
    }

    private static List<NamedId> named(java.util.stream.Stream<NamedId> s) {
        return s.distinct().sorted(Comparator.comparing(NamedId::name)).toList();
    }

    /** Employees whose pay is not being paid out: an active payout hold, or the payslip's own withheld flag. */
    private Set<UUID> heldBack(UUID runId, List<Payslip> payslips) {
        Set<UUID> held = new HashSet<>(salaryHoldRepository.findActiveEmployeeIdsByPayrollRunIdAndType(runId, SalaryHoldType.PAYOUT));
        payslips.stream().filter(Payslip::isPaymentWithheld).forEach(p -> held.add(p.getEmployeeId()));
        return held;
    }

    private List<Payslip> selected(UUID runId, List<UUID> employeeIds) {
        Set<UUID> wanted = new HashSet<>(employeeIds);
        return payslipRepository.findByPayrollRunId(runId).stream().filter(p -> wanted.contains(p.getEmployeeId())).toList();
    }

    private Map<UUID, Employee> employeesOf(List<Payslip> payslips) {
        return employeeRepository.findAllById(payslips.stream().map(Payslip::getEmployeeId).toList()).stream()
                .collect(Collectors.toMap(Employee::getUserId, Function.identity(), (a, b) -> a));
    }

    private PayslipService.PayslipFile zip(List<UUID> employeeIds, String period, String actorEmail) {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(buffer)) {
            for (UUID id : employeeIds) {
                PayslipService.PayslipFile f = payslipService.getPayslipPdf(actorEmail, id, period);
                zip.putNextEntry(new ZipEntry(f.fileName()));
                zip.write(f.data());
                zip.closeEntry();
            }
        } catch (IOException e) {
            throw new IllegalStateException("Failed to build the payslips archive", e);
        }
        return new PayslipService.PayslipFile(buffer.toByteArray(), "application/zip", "payslips-" + period + "-" + employeeIds.size() + ".zip");
    }

    private String nameOf(UUID userId) {
        return employeeRepository.findById(userId).map(Employee::getFullName)
                .orElseGet(() -> userRepository.findById(userId).map(User::getEmail).orElse("Unknown"));
    }

    private UUID actorId(String email) {
        return userRepository.findByEmail(email).orElseThrow(() -> new IllegalStateException("Actor not found")).getId();
    }

    private PayrollRun requireLocked(UUID runId) {
        PayrollRun run = runRepository.findById(runId).orElseThrow(() -> new NoSuchElementException("Payroll run not found"));
        if (!PayrollRunStatus.LOCKED.equals(run.getStatus())) throw new IllegalStateException("Payroll Outcome is available once the run is LOCKED (currently " + run.getStatus() + ")");
        return run;
    }
}
