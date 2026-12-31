package com.nforce.onehr.service;

import com.nforce.onehr.dto.LeaveLedgerDtos.AdjustmentRequest;
import com.nforce.onehr.dto.LeaveLedgerDtos.Entry;
import com.nforce.onehr.dto.LeaveLedgerDtos.LedgerView;
import com.nforce.onehr.dto.LeaveLedgerDtos.Mismatch;
import com.nforce.onehr.dto.LeaveLedgerDtos.RowResult;
import com.nforce.onehr.dto.LeaveLedgerDtos.TypeLedger;
import com.nforce.onehr.dto.LeaveLedgerDtos.UploadResult;
import com.nforce.onehr.dto.LeaveLedgerDtos.UploadRow;
import com.nforce.onehr.dto.LeaveLedgerDtos.UploadValidation;
import com.nforce.onehr.entity.Employee;
import com.nforce.onehr.entity.LeaveBalance;
import com.nforce.onehr.entity.LeaveCarryForwardTransfer;
import com.nforce.onehr.entity.LeaveLedgerEntry;
import com.nforce.onehr.entity.LeaveType;
import com.nforce.onehr.entity.User;
import com.nforce.onehr.repository.EmployeeRepository;
import com.nforce.onehr.repository.LeaveBalanceRepository;
import com.nforce.onehr.repository.LeaveCarryForwardTransferRepository;
import com.nforce.onehr.repository.LeaveLedgerEntryRepository;
import com.nforce.onehr.repository.LeaveTypeRepository;
import com.nforce.onehr.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static java.math.BigDecimal.ZERO;

/**
 * LV-11: the leave ledger as people see it — an employee's own statement, HR's view of anyone's, HR's manual
 * credits / debits (one at a time or from an Excel upload) and the reconciliation of every balance against its
 * ledger. Entries themselves are written by {@link LeaveLedger} wherever a balance changes.
 *
 * <p>Reconciliation rule for a balance row: the sum of its entries equals (credited − used) + (carried forward −
 * used − expired), less the days that left the year at year end (carried, encashed, lapsed) once it is closed.
 */
@Service
@RequiredArgsConstructor
public class LeaveLedgerService {

    private final LeaveLedgerEntryRepository entryRepository;
    private final LeaveBalanceRepository balanceRepository;
    private final LeaveCarryForwardTransferRepository transferRepository;
    private final LeaveTypeRepository typeRepository;
    private final EmployeeRepository employeeRepository;
    private final UserRepository userRepository;
    private final LeaveBalanceService balanceService;
    private final LeaveYearEndService yearEndService;
    private final LeaveLedger ledger;
    private final AuditService auditService;
    private final AuditSnapshotSerializer auditSnapshot;

    // ── Views ────────────────────────────────────────────────────────────────────────────────────

    /** The caller's own ledger for {@code year} (null = current leave year). */
    @Transactional(readOnly = true)
    public LedgerView myLedger(String actorEmail, Integer year) {
        return ledgerFor(requireActor(actorEmail).getId(), year);
    }

    /** One employee's ledger for {@code year} (null = current), one section per yearly paid type with a balance. */
    @Transactional(readOnly = true)
    public LedgerView ledgerFor(UUID employeeUserId, Integer year) {
        int y = year == null ? currentYear() : year;
        Map<UUID, LeaveType> types = new HashMap<>();
        typeRepository.findAll().forEach(t -> types.put(t.getId(), t));
        List<LeaveLedgerEntry> entries = entryRepository.findByEmployeeUserIdAndYearOrderByEntryDateAscCreatedAtAsc(employeeUserId, y);
        Set<UUID> people = new HashSet<>();
        entries.forEach(e -> { if (e.getCreatedBy() != null) people.add(e.getCreatedBy()); });
        Map<UUID, String> names = names(people);

        Map<UUID, LeaveBalance> balances = new LinkedHashMap<>();
        balanceRepository.findByEmployeeUserIdAndYear(employeeUserId, y).stream()
                .filter(b -> b.getLeaveType().isAnnualBalance())
                .sorted((a, b) -> a.getLeaveType().getName().compareToIgnoreCase(b.getLeaveType().getName()))
                .forEach(b -> balances.put(b.getLeaveType().getId(), b));
        Set<UUID> typeIds = new java.util.LinkedHashSet<>(balances.keySet());
        entries.forEach(e -> typeIds.add(e.getLeaveTypeId()));

        List<TypeLedger> out = new ArrayList<>();
        for (UUID typeId : typeIds) {
            BigDecimal running = ZERO;
            List<Entry> rows = new ArrayList<>();
            for (LeaveLedgerEntry e : entries) {
                if (!e.getLeaveTypeId().equals(typeId)) continue;
                running = running.add(e.getDays());
                rows.add(new Entry(e.getId(), e.getEntryDate(), e.getEntryType(), e.getBucket(), e.getDays(), running, e.getNote(),
                        e.getCreatedBy() == null ? "System" : names.getOrDefault(e.getCreatedBy(), "Unknown"), e.getCreatedAt()));
            }
            LeaveBalance b = balances.get(typeId);
            BigDecimal expected = b == null ? ZERO : expectedTotal(b, closedOut(b));
            LeaveType t = types.get(typeId);
            out.add(new TypeLedger(typeId, t == null ? "Unknown" : t.getName(), b == null ? null : b.getId(), rows, running,
                    expected, running.compareTo(expected) == 0));
        }
        Employee emp = employeeRepository.findById(employeeUserId).orElse(null);
        return new LedgerView(employeeUserId, emp == null ? null : emp.getFullName(), emp == null ? null : emp.getEmployeeCode(), y, out);
    }

    // ── Manual adjustment ────────────────────────────────────────────────────────────────────────

    /** HR credits (positive days) or debits (negative) one balance, with a reason. Audited and in the ledger. */
    @Transactional
    public LedgerView adjust(AdjustmentRequest req, String actorEmail) {
        User actor = requireActor(actorEmail);
        LeaveType type = typeRepository.findById(req.leaveTypeId())
                .orElseThrow(() -> new NoSuchElementException("Leave type not found"));
        String problem = problem(req.employeeUserId(), type, req.year(), req.days(), bucketOf(req.bucket()), req.reason(), null);
        if (problem != null) throw new IllegalArgumentException(problem);
        apply(req.employeeUserId(), type, req.year(), req.days(), bucketOf(req.bucket()), req.reason().trim(), actor);
        return ledgerFor(req.employeeUserId(), req.year());
    }

    private void apply(UUID employeeUserId, LeaveType type, int year, BigDecimal days, String bucket, String reason, User actor) {
        LeaveBalance b = balanceService.ensureBalance(employeeUserId, type, year);
        Map<String, Object> before = snapshot(b);
        if (LeaveLedgerEntry.CARRIED.equals(bucket)) {
            b.setCarriedForwardDays(b.getCarriedForwardDays().add(days));
        } else {
            b.setTotalDays(b.getTotalDays().add(days));
        }
        balanceRepository.save(b);
        ledger.record(employeeUserId, type, year, balanceService.today(), LeaveLedgerEntry.ADJUSTMENT, bucket, days,
                "ADJUSTMENT", b.getId(), reason, actor.getId());
        Map<String, Object> after = snapshot(b);
        after.put("days", days);
        after.put("bucket", bucket);
        after.put("reason", reason);
        auditService.log(actor.getId(), "LEAVE_BALANCE_ADJUSTED", b.getId(), auditSnapshot.toJson(before), auditSnapshot.toJson(after));
        // A closed year's balance changed: what carries forward from it may change too.
        if (year < currentYear()) {
            yearEndService.refreshTransfers(employeeUserId, type, LeaveBalanceService.yearStart(year), LeaveBalanceService.yearStart(year));
        }
    }

    /**
     * Why an adjustment can't be made, or null. {@code pendingDelta}: days already adjusted earlier in the same
     * upload for this balance and bucket (null = none), so a file can't debit the same days twice.
     */
    private String problem(UUID employeeUserId, LeaveType type, Integer year, BigDecimal days, String bucket, String reason,
                           BigDecimal pendingDelta) {
        if (type == null || !type.isAnnualBalance()) return "Only paid leave types with a yearly balance can be adjusted";
        if (employeeRepository.findById(employeeUserId).isEmpty()) return "Employee not found";
        int current = currentYear();
        if (year == null || year > current + 1 || year < current - 5) {
            return "Year must be between " + (current - 5) + " and " + (current + 1);
        }
        if (days == null || days.signum() == 0) return "Days must not be 0 (positive credits, negative debits)";
        if (days.abs().compareTo(new BigDecimal("366")) > 0) return "Days must be at most 366";
        if (days.multiply(BigDecimal.valueOf(2)).stripTrailingZeros().scale() > 0) return "Days must be in steps of 0.5";
        if (reason == null || reason.isBlank()) return "Reason is required";
        if (reason.trim().length() > 500) return "Reason must be at most 500 characters";
        if (days.signum() < 0) {
            Optional<LeaveBalance> b = balanceRepository.findByEmployeeUserIdAndLeaveTypeIdAndYear(employeeUserId, type.getId(), year);
            BigDecimal left = b.map(x -> LeaveLedgerEntry.CARRIED.equals(bucket)
                    ? LeaveBalanceService.carriedForwardAvailable(x) : x.getTotalDays().subtract(x.getUsedDays())).orElse(ZERO)
                    .add(pendingDelta == null ? ZERO : pendingDelta);
            if (left.add(days).signum() < 0) {
                return "Can't debit " + LeaveBalanceService.formatDays(days.negate()) + " day(s): only "
                        + LeaveBalanceService.formatDays(left.max(ZERO)) + " "
                        + (LeaveLedgerEntry.CARRIED.equals(bucket) ? "carried-forward " : "") + "day(s) left";
            }
        }
        return null;
    }

    // ── Bulk upload ──────────────────────────────────────────────────────────────────────────────

    /** Row-by-row check of an adjustment file; nothing is saved. */
    @Transactional(readOnly = true)
    public UploadValidation validate(List<UploadRow> upload) {
        if (upload == null || upload.isEmpty()) throw new IllegalArgumentException("The file has no rows.");
        if (upload.size() > 2000) throw new IllegalArgumentException("Upload at most 2000 rows at a time.");
        List<LeaveType> types = typeRepository.findByActiveTrueOrderByNameAsc().stream().filter(LeaveType::isAnnualBalance).toList();
        Map<String, UUID> userByCode = new HashMap<>();
        Map<UUID, String> nameById = new HashMap<>();
        for (Object[] e : employeeRepository.findActiveCodeRows()) {
            if (e[1] != null) userByCode.put(((String) e[1]).trim().toUpperCase(Locale.ROOT), (UUID) e[0]);
            nameById.put((UUID) e[0], (String) e[2]);
        }
        Map<String, BigDecimal> running = new HashMap<>();
        List<RowResult> results = new ArrayList<>();
        int errorRows = 0;
        for (UploadRow r : upload) {
            List<String> errors = new ArrayList<>();
            String code = r.employeeCode() == null ? "" : r.employeeCode().trim();
            UUID userId = userByCode.get(code.toUpperCase(Locale.ROOT));
            if (code.isEmpty()) errors.add("Employee Code is required");
            else if (userId == null) errors.add("No active employee with code " + code);
            LeaveType type = LeaveOpeningBalanceService.findType(types, r.leaveType());
            if (r.leaveType() == null || r.leaveType().isBlank()) errors.add("Leave Type is required");
            else if (type == null) errors.add("'" + r.leaveType().trim() + "' is not an active paid leave type with a yearly balance");
            Integer year = parseInt(r.year());
            if (year == null) errors.add("Year must be a year, e.g. " + currentYear());
            BigDecimal days = parseDecimal(r.days());
            if (days == null) errors.add("Days must be a number (positive to credit, negative to debit)");
            String bucket = bucketText(r.bucket());
            if (bucket == null) errors.add("Bucket must be Current or Carried forward");

            BigDecimal before = null, after = null;
            if (errors.isEmpty()) {
                String key = userId + ":" + type.getId() + ":" + year + ":" + bucket;
                BigDecimal pending = running.getOrDefault(key, ZERO);
                String p = problem(userId, type, year, days, bucket, r.reason(), pending);
                if (p != null) {
                    errors.add(p);
                } else {
                    running.put(key, pending.add(days));
                    Optional<LeaveBalance> b = balanceRepository.findByEmployeeUserIdAndLeaveTypeIdAndYear(userId, type.getId(), year);
                    before = b.map(x -> expectedTotal(x, closedOut(x))).orElse(ZERO).add(pending);
                    after = before.add(days);
                }
            }
            if (!errors.isEmpty()) errorRows++;
            results.add(new RowResult(r.rowNumber(), code, userId == null ? null : nameById.get(userId),
                    type == null ? r.leaveType() : type.getName(), year, days, bucket, before, after, errors));
        }
        return new UploadValidation(upload.size(), errorRows, results);
    }

    /** Applies a clean file, all rows in one transaction (re-validated first; any error refuses the whole file). */
    @Transactional
    public UploadResult applyUpload(List<UploadRow> upload, String actorEmail) {
        User actor = requireActor(actorEmail);
        UploadValidation v = validate(upload);
        if (v.errorRows() > 0) {
            throw new IllegalArgumentException("Fix the " + v.errorRows() + " row(s) with errors first; nothing was saved.");
        }
        Map<String, LeaveType> typesByName = new HashMap<>();
        typeRepository.findAll().forEach(t -> typesByName.put(t.getName(), t));
        Map<String, UUID> userByCode = new HashMap<>();
        for (Object[] e : employeeRepository.findActiveCodeRows()) {
            if (e[1] != null) userByCode.put(((String) e[1]).trim().toUpperCase(Locale.ROOT), (UUID) e[0]);
        }
        int applied = 0;
        for (int i = 0; i < upload.size(); i++) {
            RowResult res = v.results().get(i);
            UploadRow row = upload.get(i);
            apply(userByCode.get(res.employeeCode().toUpperCase(Locale.ROOT)), typesByName.get(res.leaveType()), res.year(),
                    res.days(), res.bucket(), "Bulk adjustment: " + row.reason().trim(), actor);
            applied++;
        }
        return new UploadResult(applied);
    }

    // ── Reconciliation ───────────────────────────────────────────────────────────────────────────

    /** Balances of {@code year} (null = current) whose ledger doesn't add up to them; empty = all reconcile. */
    @Transactional(readOnly = true)
    public List<Mismatch> reconcile(Integer year) {
        int y = year == null ? currentYear() : year;
        Map<String, BigDecimal> totals = new HashMap<>();
        for (Object[] row : entryRepository.totalsForYear(y)) {
            totals.put(row[0] + ":" + row[1], (BigDecimal) row[3]);
        }
        Map<String, BigDecimal> closed = new HashMap<>();
        for (LeaveCarryForwardTransfer t : transferRepository.findByFromYear(y)) {
            closed.merge(t.getEmployeeUserId() + ":" + t.getLeaveType().getId(), closedOut(t), BigDecimal::add);
        }
        List<LeaveBalance> off = new ArrayList<>();
        Map<LeaveBalance, BigDecimal[]> figures = new HashMap<>();
        for (LeaveBalance b : balanceRepository.findByYear(y)) {
            if (!b.getLeaveType().isAnnualBalance()) continue;
            String key = b.getEmployeeUserId() + ":" + b.getLeaveType().getId();
            BigDecimal expected = expectedTotal(b, closed.getOrDefault(key, ZERO));
            BigDecimal ledgerTotal = totals.getOrDefault(key, ZERO);
            if (expected.compareTo(ledgerTotal) != 0) {
                off.add(b);
                figures.put(b, new BigDecimal[] {ledgerTotal, expected});
            }
        }
        Set<UUID> ids = new HashSet<>();
        off.forEach(b -> ids.add(b.getEmployeeUserId()));
        Map<UUID, String> names = names(ids);
        Map<UUID, String> codes = new HashMap<>();
        if (!ids.isEmpty()) {
            for (Object[] row : employeeRepository.findCodesByUserIds(ids)) codes.put((UUID) row[0], (String) row[1]);
        }
        return off.stream().map(b -> {
            BigDecimal[] f = figures.get(b);
            return new Mismatch(b.getEmployeeUserId(), names.get(b.getEmployeeUserId()), codes.get(b.getEmployeeUserId()),
                    b.getLeaveType().getName(), y, f[0], f[1], f[1].subtract(f[0]));
        }).toList();
    }

    // ── helpers ──────────────────────────────────────────────────────────────────────────────────

    /** What the balance row holds by the reconciliation rule. */
    static BigDecimal expectedTotal(LeaveBalance b, BigDecimal closedOut) {
        return b.getTotalDays().subtract(b.getUsedDays())
                .add(b.getCarriedForwardDays().subtract(b.getCarriedForwardUsedDays()).subtract(b.getCarriedForwardExpiredDays()))
                .subtract(closedOut);
    }

    private BigDecimal closedOut(LeaveBalance b) {
        return transferRepository.findByEmployeeUserIdAndLeaveTypeIdAndFromYear(b.getEmployeeUserId(), b.getLeaveType().getId(), b.getYear())
                .map(LeaveLedgerService::closedOut).orElse(ZERO);
    }

    private static BigDecimal closedOut(LeaveCarryForwardTransfer t) {
        return nz(t.getCarriedDays()).add(nz(t.getEncashedDays())).add(nz(t.getLapsedDays()));
    }

    private static BigDecimal nz(BigDecimal d) {
        return d == null ? ZERO : d;
    }

    private static Map<String, Object> snapshot(LeaveBalance b) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("employeeUserId", b.getEmployeeUserId().toString());
        m.put("leaveTypeCode", b.getLeaveType().getCode());
        m.put("year", b.getYear());
        m.put("entitlementDays", b.getTotalDays());
        m.put("carriedForwardDays", b.getCarriedForwardDays());
        return m;
    }

    private static String bucketOf(String bucket) {
        return LeaveLedgerEntry.CARRIED.equals(bucket) ? LeaveLedgerEntry.CARRIED : LeaveLedgerEntry.CURRENT;
    }

    /** Blank / "Current" -> CURRENT; "Carried forward" / "CARRIED_FORWARD" -> CARRIED_FORWARD; anything else null. */
    static String bucketText(String text) {
        if (text == null || text.isBlank()) return LeaveLedgerEntry.CURRENT;
        String t = text.trim().toUpperCase(Locale.ROOT).replace(' ', '_').replace('-', '_');
        if (t.equals("CURRENT")) return LeaveLedgerEntry.CURRENT;
        if (t.equals("CARRIED_FORWARD") || t.equals("CARRY_FORWARD") || t.equals("CF")) return LeaveLedgerEntry.CARRIED;
        return null;
    }

    private static Integer parseInt(String s) {
        try {
            return s == null || s.isBlank() ? null : Integer.valueOf(new BigDecimal(s.trim()).intValueExact());
        } catch (ArithmeticException | NumberFormatException e) {
            return null;
        }
    }

    private static BigDecimal parseDecimal(String s) {
        try {
            return s == null || s.isBlank() ? null : new BigDecimal(s.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private Map<UUID, String> names(Set<UUID> ids) {
        Map<UUID, String> names = new HashMap<>();
        if (ids.isEmpty()) return names;
        for (Object[] row : employeeRepository.findNamesByUserIds(ids)) names.put((UUID) row[0], (String) row[1]);
        return names;
    }

    private int currentYear() {
        return LeaveBalanceService.leaveYearOf(balanceService.today());
    }

    private User requireActor(String email) {
        return userRepository.findByEmail(email).orElseThrow(() -> new IllegalStateException("Actor not found"));
    }
}
