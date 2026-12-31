package com.nforce.onehr.service;

import com.nforce.onehr.dto.payroll.PayrollOutcomeDtos.*;
import com.nforce.onehr.dto.payroll.NeedsAttentionItemResponse;
import com.nforce.onehr.entity.*;
import com.nforce.onehr.repository.*;
import lombok.RequiredArgsConstructor;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.YearMonth;
import java.time.format.TextStyle;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * PRK-06 — the on-screen Pay Register of a processed run: one row per employee with every earning and deduction component,
 * a cost totals line that follows the filters, an Excel download of the same filtered rows, and the workings of one employee.
 */
@Service
@RequiredArgsConstructor
public class PayrollRunPayRegisterService {

    public static final String PROCESSED = "PROCESSED";
    public static final String ON_HOLD = "ON_HOLD";
    public static final String NEEDS_ATTENTION = "NEEDS_ATTENTION";

    private static final Set<String> EARNING_TYPES = Set.of(SalaryComponentType.EARNING, SalaryComponentType.AD_HOC_EARNING, SalaryComponentType.REIMBURSEMENT);
    private static final Set<String> DEDUCTION_TYPES = Set.of(SalaryComponentType.DEDUCTION, SalaryComponentType.AD_HOC_DEDUCTION);
    /** Payslip line name -> statutory rule type whose override changes it. */
    private static final Map<String, String> STATUTORY_LINES = Map.of(
            "PF", "PF", "Employer PF", "PF", "ESI", "ESI", "Employer ESI", "ESI", "Professional Tax", "PROFESSIONAL_TAX",
            "TDS", "TDS", "Labour Welfare Fund", "LWF", "Employer LWF", "LWF");

    private final PayrollRunRepository runRepository;
    private final PayslipRepository payslipRepository;
    private final PayslipLineItemRepository lineItemRepository;
    private final EmployeeRepository employeeRepository;
    private final SalaryHoldRepository salaryHoldRepository;
    private final PayrollRunService payrollRunService;
    private final EmployeeCompensationRepository compensationRepository;
    private final SalaryStructureComponentRepository structureComponentRepository;
    private final SalaryStructureResolutionService resolutionService;
    private final StatutoryDeductionOverrideRepository overrideRepository;
    private final OutsideAnnualPayService outsideAnnualPayService;

    @Transactional(readOnly = true)
    public PayRegister register(UUID runId, RegisterFilter filter) {
        PayrollRun run = requireRegisterRun(runId);
        Loaded all = load(run);
        List<RegisterRow> rows = all.rows.stream().filter(r -> matches(r, all.employees.get(r.employeeId()), filter)).toList();
        return new PayRegister(monthLabel(run), run.getCycleStart(), run.getCycleEnd(), run.getStatus(), all.columns, rows, totals(rows, all.contributions), options(all));
    }

    @Transactional(readOnly = true)
    public PayslipService.PayslipFile excel(UUID runId, RegisterFilter filter) {
        PayrollRun run = requireRegisterRun(runId);
        Loaded all = load(run);
        List<RegisterRow> rows = all.rows.stream().filter(r -> matches(r, all.employees.get(r.employeeId()), filter)).toList();
        List<String> fixed = List.of("Status", "Employee No.", "Name", "Job Title", "Date of Joining", "Date of Birth", "Department", "Worker Type", "Business Unit", "Payable Days", "LOP", "Gross");
        try (XSSFWorkbook wb = new XSSFWorkbook()) {
            Sheet sheet = wb.createSheet("Pay Register");
            CellStyle bold = wb.createCellStyle();
            Font f = wb.createFont();
            f.setBold(true);
            bold.setFont(f);
            Row head = sheet.createRow(0);
            int c = 0;
            for (String h : fixed) cell(head, c++, h, bold);
            for (RegisterColumn col : all.columns) cell(head, c++, col.name(), bold);
            cell(head, c, "Net Pay", bold);
            int r = 1;
            for (RegisterRow row : rows) {
                Row x = sheet.createRow(r++);
                int i = 0;
                cell(x, i++, label(row.status()), null);
                cell(x, i++, row.employeeCode(), null);
                cell(x, i++, row.employeeName(), null);
                cell(x, i++, row.jobTitle(), null);
                cell(x, i++, row.dateOfJoining() == null ? null : row.dateOfJoining().toString(), null);
                cell(x, i++, row.dateOfBirth() == null ? null : row.dateOfBirth().toString(), null);
                cell(x, i++, row.department(), null);
                cell(x, i++, row.workerType(), null);
                cell(x, i++, row.businessUnit(), null);
                num(x, i++, row.payableDays());
                num(x, i++, row.lopDays());
                num(x, i++, row.gross());
                for (RegisterColumn col : all.columns) num(x, i++, row.amounts().get(col.name()));
                num(x, i, row.netPay());
            }
            RegisterTotals t = totals(rows, all.contributions);
            Row tr = sheet.createRow(r + 1);
            cell(tr, 0, "Employee Deposit " + t.employeeDeposit() + " + Total Deductions " + t.totalDeductions() + " + Total Contributions "
                    + t.totalContributions() + " = Total Payroll Cost " + t.totalPayrollCost(), bold);
            for (int k = 0; k < fixed.size() + all.columns.size() + 1; k++) sheet.autoSizeColumn(k);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            wb.write(out);
            return new PayslipService.PayslipFile(out.toByteArray(), "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                    "pay-register-" + YearMonth.from(run.getCycleEnd()) + ".xlsx");
        } catch (IOException e) {
            throw new IllegalStateException("Could not build the pay register workbook", e);
        }
    }

    /** One employee's workings: cycle days, payable days, LOP and proration, each component (structure -> prorated), statutory, ad-hoc, arrears, net. */
    @Transactional(readOnly = true)
    public Calculation calculation(UUID runId, UUID employeeId) {
        PayrollRun run = requireRegisterRun(runId);
        Payslip p = payslipRepository.findByPayrollRunIdAndEmployeeId(runId, employeeId)
                .orElseThrow(() -> new NoSuchElementException("No payslip for this employee in this run"));
        Employee e = employeeRepository.findById(employeeId).orElseThrow(() -> new NoSuchElementException("Employee not found"));
        List<PayslipLineItem> items = lineItemRepository.findByPayslipId(p.getId());

        Map<String, BigDecimal> structure = structureMonthly(employeeId, run);
        Set<String> overridden = overrideRepository.findByEmployeeId(employeeId).stream()
                .filter(o -> run.getCycleStart().equals(o.getCycleStart()) && run.getCycleEnd().equals(o.getCycleEnd()))
                .map(StatutoryDeductionOverride::getRuleType).collect(Collectors.toSet());

        List<CalcLine> lines = new ArrayList<>();
        BigDecimal basic = BigDecimal.ZERO;
        for (PayslipLineItem li : items) {
            String type = li.getComponentType();
            String group = SalaryComponentType.CONTRIBUTION.equals(type) ? "CONTRIBUTION" : DEDUCTION_TYPES.contains(type) ? "DEDUCTION" : "EARNING";
            boolean statutory = STATUTORY_LINES.containsKey(li.getComponentName());
            String category = statutory ? "STATUTORY"
                    : type.startsWith("AD_HOC") ? "AD_HOC"
                    : li.getComponentName().startsWith("Arrears") ? "ARREARS"
                    : structure.containsKey(li.getComponentName()) ? "SALARY" : "OTHER";
            boolean over = statutory && overridden.contains(STATUTORY_LINES.get(li.getComponentName()));
            if ("Basic".equalsIgnoreCase(li.getComponentName())) basic = li.getAmount();
            lines.add(new CalcLine(li.getComponentName(), group, category, "SALARY".equals(category) ? structure.get(li.getComponentName()) : null,
                    li.getAmount(), li.isProrated(), over));
        }
        lines.sort(Comparator.comparing((CalcLine l) -> order(l.category())).thenComparing(CalcLine::name));
        BigDecimal payable = payable(p);
        return new Calculation(employeeId, run.getPayGroupId(), e.getFullName(), e.getEmployeeCode(), run.getCycleStart(), run.getCycleEnd(), run.getStatus(),
                PayrollRunStatus.isEditable(run.getStatus()), p.getCycleDays(), p.getEmployedDays(), p.getLopDays(), payable, p.getProrationFactor(), p.getCtc(),
                basic, p.getGrossPay(), lines, p.getGrossPay(), p.getTotalDeductions(), p.getNetPay());
    }

    // ------------------------------------------------------------------ internals

    private record Loaded(List<RegisterColumn> columns, List<RegisterRow> rows, Map<UUID, Employee> employees, Map<UUID, BigDecimal> contributions) {}

    private Loaded load(PayrollRun run) {
        List<Payslip> payslips = payslipRepository.findByPayrollRunId(run.getId());
        Map<UUID, Employee> employees = employeeRepository.findAllById(payslips.stream().map(Payslip::getEmployeeId).toList()).stream()
                .collect(Collectors.toMap(Employee::getUserId, Function.identity(), (a, b) -> a));

        Map<UUID, Map<String, BigDecimal>> amounts = new HashMap<>();
        Map<UUID, BigDecimal> contributions = new HashMap<>();
        Map<String, String> groups = new LinkedHashMap<>();
        Map<String, Integer> display = new HashMap<>();
        for (Object[] row : lineItemRepository.findRowsByPayrollRunId(run.getId())) {
            UUID employeeId = (UUID) row[0];
            String name = (String) row[2];
            String type = (String) row[3];
            BigDecimal amount = (BigDecimal) row[4];
            if (SalaryComponentType.CONTRIBUTION.equals(type)) {
                contributions.merge(employeeId, amount, BigDecimal::add);
                continue;
            }
            groups.putIfAbsent(name, DEDUCTION_TYPES.contains(type) ? "DEDUCTION" : "EARNING");
            amounts.computeIfAbsent(employeeId, k -> new HashMap<>()).merge(name, amount, BigDecimal::add);
        }
        // TX-02: components paid outside the annual salary get their own columns, after the regular earnings.
        Set<String> outsideNames = new java.util.TreeSet<>();
        outsideAnnualPayService.byEmployee(run.getId()).values().forEach(m -> outsideNames.addAll(m.keySet()));
        List<RegisterColumn> columns = new ArrayList<>();
        groups.entrySet().stream().filter(g -> "EARNING".equals(g.getValue()) && !outsideNames.contains(g.getKey())).map(Map.Entry::getKey).sorted().forEach(n -> columns.add(new RegisterColumn(n, "EARNING")));
        outsideNames.stream().filter(groups::containsKey).forEach(n -> columns.add(new RegisterColumn(n, "OUTSIDE_ANNUAL")));
        groups.entrySet().stream().filter(g -> "DEDUCTION".equals(g.getValue())).map(Map.Entry::getKey).sorted().forEach(n -> columns.add(new RegisterColumn(n, "DEDUCTION")));

        Map<UUID, List<String>> attention = payrollRunService.getPreApprovalSummary(run.getId()).getNeedsAttentionDetails().stream()
                .collect(Collectors.toMap(NeedsAttentionItemResponse::getEmployeeId, NeedsAttentionItemResponse::getReasons, (a, b) -> a));
        Set<UUID> payoutHolds = salaryHoldRepository.findActiveEmployeeIdsByPayrollRunIdAndType(run.getId(), SalaryHoldType.PAYOUT);

        List<RegisterRow> rows = new ArrayList<>();
        for (Payslip p : payslips) {
            Employee e = employees.get(p.getEmployeeId());
            List<String> reasons = attention.getOrDefault(p.getEmployeeId(), List.of());
            String status = !reasons.isEmpty() ? NEEDS_ATTENTION : (p.isPaymentWithheld() || payoutHolds.contains(p.getEmployeeId())) ? ON_HOLD : PROCESSED;
            rows.add(new RegisterRow(p.getEmployeeId(), status, reasons, e == null ? null : e.getEmployeeCode(), e == null ? "Unknown" : e.getFullName(),
                    e == null || e.getDesignation() == null ? null : e.getDesignation().getTitle(), e == null ? null : e.getJoiningDate(), e == null ? null : e.getDateOfBirth(),
                    e == null || e.getDepartment() == null ? null : e.getDepartment().getName(), e == null ? null : e.getEmploymentType(),
                    e == null || e.getBusinessUnit() == null ? null : e.getBusinessUnit().getName(), e == null || e.getLocation() == null ? null : e.getLocation().getName(),
                    payable(p), p.getLopDays(), p.getGrossPay(), amounts.getOrDefault(p.getEmployeeId(), Map.of()), p.getNetPay()));
        }
        rows.sort(Comparator.comparing(r -> r.employeeName() == null ? "" : r.employeeName().toLowerCase()));
        return new Loaded(columns, rows, employees, contributions);
    }

    private static RegisterTotals totals(List<RegisterRow> rows, Map<UUID, BigDecimal> contributions) {
        BigDecimal deposit = BigDecimal.ZERO, deductions = BigDecimal.ZERO, contrib = BigDecimal.ZERO;
        for (RegisterRow r : rows) {
            deposit = deposit.add(r.netPay());
            deductions = deductions.add(r.gross().subtract(r.netPay()));
            contrib = contrib.add(contributions.getOrDefault(r.employeeId(), BigDecimal.ZERO));
        }
        return new RegisterTotals(rows.size(), deposit, deductions, contrib, deposit.add(deductions).add(contrib));
    }

    private static boolean matches(RegisterRow r, Employee e, RegisterFilter f) {
        if (f == null) return true;
        if (f.status() != null && !f.status().isBlank() && !f.status().equals(r.status())) return false;
        if (f.workerType() != null && !f.workerType().isBlank() && !f.workerType().equals(r.workerType())) return false;
        if (f.businessUnitId() != null && (e == null || e.getBusinessUnit() == null || !f.businessUnitId().equals(e.getBusinessUnit().getId()))) return false;
        if (f.departmentId() != null && (e == null || e.getDepartment() == null || !f.departmentId().equals(e.getDepartment().getId()))) return false;
        return f.locationId() == null || (e != null && e.getLocation() != null && f.locationId().equals(e.getLocation().getId()));
    }

    private static RegisterOptions options(Loaded all) {
        Collection<Employee> es = all.employees.values();
        return new RegisterOptions(
                es.stream().map(Employee::getEmploymentType).filter(Objects::nonNull).distinct().sorted().toList(),
                es.stream().map(Employee::getBusinessUnit).filter(Objects::nonNull).map(b -> new NamedId(b.getId(), b.getName())).distinct().sorted(Comparator.comparing(NamedId::name)).toList(),
                es.stream().map(Employee::getDepartment).filter(Objects::nonNull).map(d -> new NamedId(d.getId(), d.getName())).distinct().sorted(Comparator.comparing(NamedId::name)).toList(),
                es.stream().map(Employee::getLocation).filter(Objects::nonNull).map(l -> new NamedId(l.getId(), l.getName())).distinct().sorted(Comparator.comparing(NamedId::name)).toList());
    }

    /** Payable days = days employed in the cycle less LOP (the numerator of the proration factor). */
    private static BigDecimal payable(Payslip p) {
        return BigDecimal.valueOf(p.getEmployedDays()).subtract(p.getLopDays()).max(BigDecimal.ZERO).setScale(2, RoundingMode.HALF_UP);
    }

    /** Monthly amount of each structure component at full pay, by component name. */
    private Map<String, BigDecimal> structureMonthly(UUID employeeId, PayrollRun run) {
        return compensationRepository.findByEmployeeIdAndEffectiveAt(employeeId, run.getCycleEnd()).map(c -> {
            List<SalaryStructureComponent> parts = structureComponentRepository.findByStructureId(c.getStructure().getId());
            Map<UUID, BigDecimal> annual = resolutionService.resolveAnnualValues(parts, c.getCtc());
            Map<String, BigDecimal> out = new HashMap<>();
            for (SalaryStructureComponent sc : parts) {
                out.put(sc.getComponent().getName(), annual.get(sc.getId()).divide(BigDecimal.valueOf(12), 2, RoundingMode.HALF_UP));
            }
            return out;
        }).orElse(Map.of());
    }

    private static int order(String category) {
        return switch (category) { case "SALARY" -> 0; case "ARREARS" -> 1; case "AD_HOC" -> 2; case "STATUTORY" -> 3; default -> 4; };
    }

    private static String label(String status) {
        return switch (status) { case ON_HOLD -> "On hold"; case NEEDS_ATTENTION -> "Needs attention"; default -> "Processed"; };
    }

    private static String monthLabel(PayrollRun run) {
        YearMonth ym = YearMonth.from(run.getCycleEnd());
        return ym.getMonth().getDisplayName(TextStyle.SHORT, Locale.ENGLISH).toUpperCase() + " " + ym.getYear();
    }

    private PayrollRun requireRegisterRun(UUID runId) {
        PayrollRun run = runRepository.findById(runId).orElseThrow(() -> new NoSuchElementException("Payroll run not found"));
        if (PayrollRunStatus.OPEN.equals(run.getStatus())) throw new IllegalStateException("The Pay Register is available once payroll has been processed");
        return run;
    }

    private static void cell(Row row, int col, String v, CellStyle style) {
        Cell c = row.createCell(col);
        c.setCellValue(v == null ? "" : v);
        if (style != null) c.setCellStyle(style);
    }

    private static void num(Row row, int col, BigDecimal v) {
        if (v != null) row.createCell(col).setCellValue(v.doubleValue());
    }
}
