package com.nforce.onehr.service;

import com.nforce.onehr.dto.payroll.EmployeeFinancialDetailsResponse;
import com.nforce.onehr.dto.payroll.MissingBankDetailsEntry;
import com.nforce.onehr.dto.payroll.UpdateEmployeeFinancialDetailsRequest;
import com.nforce.onehr.entity.Employee;
import com.nforce.onehr.entity.User;
import com.nforce.onehr.repository.EmployeeRepository;
import com.nforce.onehr.repository.UserRepository;
import com.nforce.onehr.security.SensitiveDataMasker;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Keka restyle (payroll module) — "Import Financial Information" (§3.4): a Payroll Admin editing
 * another employee's bank/PAN/UAN/ESI details. There was no admin write path for these fields at
 * all before this — only {@link ProfileService#update}, which is self-service only (resolved from
 * the caller's own JWT, never a path employeeId). Audited (unlike the similarly small
 * PayGroupFilingDetailsService/PayslipSettingsService): this is someone other than the record's
 * owner changing sensitive bank/statutory data, which is exactly the kind of change an audit
 * trail exists for.
 */
@Service
@RequiredArgsConstructor
public class EmployeeFinancialDetailsService {

    private final EmployeeRepository employeeRepository;
    private final UserRepository userRepository;
    private final AuditService auditService;
    private final AuditSnapshotSerializer auditSnapshot;

    /** The unmasked bank and statutory details of one employee (Employee Finances → Bank &amp; Statutory, and the
     * import wizard's per-row read). An unmasked view is recorded as USER_SENSITIVE_DATA_VIEWED, like ProfileService's. */
    @Transactional(readOnly = true)
    public EmployeeFinancialDetailsResponse get(UUID employeeId, String viewerEmail) {
        Employee employee = requireEmployee(employeeId);
        List<String> fields = sensitiveFields(employee);
        if (!fields.isEmpty()) {
            auditService.log(requireActor(viewerEmail).getId(), SENSITIVE_VIEWED, employeeId,
                    null, viewedJson(fields, SOURCE_EMPLOYEE_FINANCES));
        }
        return toResponse(employee);
    }

    // Keka restyle — "Financial Information" report (§3.6): every employee's bank/PAN/UAN/ESI
    // details in one table, same unmasked admin view as the single-employee read above, so each
    // employee whose sensitive data is in it gets their own audit entry (whose data, not just "a report").
    @Transactional(readOnly = true)
    public List<EmployeeFinancialDetailsResponse> listAll(String viewerEmail) {
        List<Employee> employees = employeeRepository.findAll();
        List<AuditService.Target> viewed = new ArrayList<>();
        for (Employee e : employees) {
            List<String> fields = sensitiveFields(e);
            if (!fields.isEmpty()) viewed.add(new AuditService.Target(e.getUserId(), viewedJson(fields, SOURCE_REPORT)));
        }
        if (!viewed.isEmpty()) auditService.logAll(requireActor(viewerEmail).getId(), SENSITIVE_VIEWED, viewed);
        return employees.stream().map(this::toResponse).collect(Collectors.toList());
    }

    /** US-F03 — employees whose payroll bank details are incomplete. Names and which fields are
     * missing only: the list never needs the values, so it carries none and is not a sensitive view. */
    @Transactional(readOnly = true)
    public List<MissingBankDetailsEntry> listMissingBank() {
        return employeeRepository.findAll().stream()
                .map(e -> {
                    List<String> missing = new ArrayList<>();
                    if (blank(e.getBankAccountNumber())) missing.add("bankAccountNumber");
                    if (blank(e.getBankName())) missing.add("bankName");
                    if (blank(e.getBankIfsc())) missing.add("bankIfsc");
                    return missing.isEmpty() ? null
                            : new MissingBankDetailsEntry(e.getUserId(), e.getEmployeeCode(), e.getFullName(), missing);
                })
                .filter(java.util.Objects::nonNull)
                .collect(Collectors.toList());
    }

    static final String SENSITIVE_VIEWED = "USER_SENSITIVE_DATA_VIEWED";
    static final String SOURCE_EMPLOYEE_FINANCES = "Employee Finances";
    static final String SOURCE_REPORT = "Financial Information report";

    /** Names of the sensitive fields that hold a value: the audit entry lists these, never the values. */
    static List<String> sensitiveFields(Employee e) {
        List<String> fields = new ArrayList<>();
        addIfPresent(fields, "bankAccountNumber", e.getBankAccountNumber());
        addIfPresent(fields, "bankName", e.getBankName());
        addIfPresent(fields, "bankIfsc", e.getBankIfsc());
        addIfPresent(fields, "accountHolderName", e.getAccountHolderName());
        addIfPresent(fields, "panNumber", e.getPanNumber());
        addIfPresent(fields, "uanNumber", e.getUanNumber());
        addIfPresent(fields, "esiNumber", e.getEsiNumber());
        addIfPresent(fields, "pfNumber", e.getPfNumber());
        addIfPresent(fields, "nameAsPerPf", e.getNameAsPerPf());
        addIfPresent(fields, "professionalTaxNumber", e.getProfessionalTaxNumber());
        return fields;
    }

    private static void addIfPresent(List<String> fields, String name, String value) {
        if (!blank(value)) fields.add(name);
    }

    private String viewedJson(List<String> fields, String source) {
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("fields", fields);
        after.put("source", source);
        return auditSnapshot.toJson(after);
    }

    private User requireActor(String email) {
        return userRepository.findByEmail(email).orElseThrow(() -> new IllegalStateException("Actor not found"));
    }

    private static boolean blank(String s) { return s == null || s.isBlank(); }

    // 4 letters, literal 0, 6 alphanumerics.
    private static final java.util.regex.Pattern IFSC = java.util.regex.Pattern.compile("[A-Z]{4}0[A-Z0-9]{6}");

    @Transactional
    public EmployeeFinancialDetailsResponse update(UUID employeeId, UpdateEmployeeFinancialDetailsRequest req, String actorEmail) {
        if (req.getBankIfsc() != null && !req.getBankIfsc().isBlank()
                && !IFSC.matcher(req.getBankIfsc().trim().toUpperCase()).matches()) {
            throw new IllegalArgumentException("IFSC must be 11 characters with 0 as the 5th character");
        }
        Employee employee = requireEmployee(employeeId);
        String before = auditSnapshot.toJson(snapshot(employee));

        if (req.getBankAccountNumber() != null) employee.setBankAccountNumber(req.getBankAccountNumber().trim());
        if (req.getBankName() != null) employee.setBankName(req.getBankName().trim());
        if (req.getAccountHolderName() != null) employee.setAccountHolderName(req.getAccountHolderName().trim());
        if (req.getBankIfsc() != null) employee.setBankIfsc(req.getBankIfsc().trim().toUpperCase());
        if (req.getPanNumber() != null) employee.setPanNumber(req.getPanNumber().trim().toUpperCase());
        if (req.getUanNumber() != null) employee.setUanNumber(req.getUanNumber().trim());
        if (req.getEsiNumber() != null) employee.setEsiNumber(req.getEsiNumber().trim());
        if (req.getPfEnabled() != null) employee.setPfEnabled(req.getPfEnabled());
        if (req.getPfNumber() != null) employee.setPfNumber(req.getPfNumber().trim());
        if (req.getPfRegistrationDate() != null) employee.setPfRegistrationDate(req.getPfRegistrationDate());
        if (req.getNameAsPerPf() != null) employee.setNameAsPerPf(req.getNameAsPerPf().trim());
        if (req.getEsiEnabled() != null) employee.setEsiEnabled(req.getEsiEnabled());
        if (req.getProfessionalTaxNumber() != null) employee.setProfessionalTaxNumber(req.getProfessionalTaxNumber().trim());
        employeeRepository.save(employee);

        User actor = requireActor(actorEmail);
        String after = auditSnapshot.toJson(snapshot(employee));
        // targetId is the employee's own id directly — AuditTargetResolver's default fallback
        // (no LEAVE_REQUEST_/EXPENSE_/ATTENDANCE_ prefix match) treats it as exactly that.
        auditService.log(actor.getId(), "EMPLOYEE_FINANCIAL_DETAILS_UPDATED", employeeId, before, after);

        return toResponse(employee);
    }

    private Employee requireEmployee(UUID employeeId) {
        return employeeRepository.findById(employeeId)
                .orElseThrow(() -> new NoSuchElementException("Employee not found: " + employeeId));
    }

    // US-C21 — "mask PAN/account numbers in logs": unlike the live edit/import screen (which needs
    // the real value to let a Payroll Admin correct it), the audit trail only ever needs to show
    // THAT a sensitive field changed, same principle ProfileService#auditSensitiveView already
    // follows for its own fields (field names only, never raw values, in that case). Bank account
    // and PAN specifically are identifier-like enough to mask here rather than omit outright, so a
    // reviewer can still tell whether a near-identical vs a wholesale-different value was entered.
    private Map<String, Object> snapshot(Employee e) {
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("bankAccountNumber", SensitiveDataMasker.maskId(e.getBankAccountNumber()));
        snapshot.put("bankName", e.getBankName());
        snapshot.put("bankIfsc", e.getBankIfsc());
        snapshot.put("accountHolderName", e.getAccountHolderName());
        snapshot.put("panNumber", SensitiveDataMasker.maskId(e.getPanNumber()));
        snapshot.put("uanNumber", e.getUanNumber());
        snapshot.put("esiNumber", e.getEsiNumber());
        snapshot.put("pfEnabled", e.isPfEnabled());
        snapshot.put("pfNumber", e.getPfNumber());
        snapshot.put("pfRegistrationDate", e.getPfRegistrationDate());
        snapshot.put("nameAsPerPf", e.getNameAsPerPf());
        snapshot.put("esiEnabled", e.isEsiEnabled());
        snapshot.put("professionalTaxNumber", e.getProfessionalTaxNumber());
        return snapshot;
    }

    private EmployeeFinancialDetailsResponse toResponse(Employee e) {
        return EmployeeFinancialDetailsResponse.builder()
                .employeeId(e.getUserId())
                .employeeCode(e.getEmployeeCode())
                .employeeName(e.getFullName())
                .bankAccountNumber(e.getBankAccountNumber())
                .bankName(e.getBankName())
                .bankIfsc(e.getBankIfsc())
                .accountHolderName(e.getAccountHolderName())
                .panNumber(e.getPanNumber())
                .uanNumber(e.getUanNumber())
                .esiNumber(e.getEsiNumber())
                .pfEnabled(e.isPfEnabled())
                .pfNumber(e.getPfNumber())
                .pfRegistrationDate(e.getPfRegistrationDate())
                .nameAsPerPf(e.getNameAsPerPf())
                .esiEnabled(e.isEsiEnabled())
                .professionalTaxNumber(e.getProfessionalTaxNumber())
                .build();
    }
}
