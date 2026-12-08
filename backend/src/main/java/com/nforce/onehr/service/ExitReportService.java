package com.nforce.onehr.service;

import com.nforce.onehr.dto.exit.ExitDtos.*;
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
import java.time.LocalDate;
import java.time.Month;
import java.time.YearMonth;
import java.time.format.TextStyle;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * US-E16: HR's exit dashboard. Tiles and table are computed from the same filtered set, so a tile count always equals
 * the rows it filters to; the Excel export is that same set and the same columns. Attrition % for a month is
 * exits in the month / average headcount x 100, where average headcount is the mean of the opening and closing headcount.
 */
@Service
@RequiredArgsConstructor
public class ExitReportService {

    public static final String[] COLUMNS = {"Employee", "Code", "Department", "Location", "Exit type", "Status", "Reason",
            "Resignation date", "Last working day", "F&F", "Clearance"};
    private static final Set<String> PENDING_APPROVAL = Set.of(ExitCase.PENDING_MANAGER, ExitCase.UNDER_DISCUSSION, ExitCase.PENDING_HR);
    private static final Set<String> REAL_EXIT = Set.of(ExitCase.APPROVED, ExitCase.CLEARANCE_COMPLETED, ExitCase.COMPLETED);

    private final ExitCaseRepository caseRepository;
    private final ExitFnfRepository fnfRepository;
    private final ExitClearanceTaskRepository taskRepository;
    private final EmployeeRepository employeeRepository;

    /** Everything the table can be filtered by. A null/blank field means "any". */
    public record Filter(String department, String location, String exitType, String status, LocalDate from, LocalDate to, String tile) {}

    // ================================================================== pure rules (unit-tested)

    /** Exits in the month / average headcount x 100, to two decimals; 0 when there was no headcount. */
    public static double attritionPercent(long exits, double averageHeadcount) {
        if (averageHeadcount <= 0) return 0;
        return BigDecimal.valueOf(exits * 100.0 / averageHeadcount).setScale(2, RoundingMode.HALF_UP).doubleValue();
    }

    /** Employees on the books at the end of {@code date}: joined on or before it, and not yet gone (last working day after it). */
    static long headcountOn(LocalDate date, Collection<Employee> employees, Map<UUID, LocalDate> exitDate) {
        return employees.stream().filter(e -> (e.getJoiningDate() == null || !e.getJoiningDate().isAfter(date))
                && (exitDate.get(e.getUserId()) == null || exitDate.get(e.getUserId()).isAfter(date))).count();
    }

    // ================================================================== table and tiles

    @Transactional(readOnly = true)
    public ExitReport report(Filter f) {
        LocalDate today = LocalDate.now();
        List<CaseRow> all = rows(f);
        ReportTiles tiles = new ReportTiles(
                all.stream().filter(r -> r.c.isActive()).count(),
                all.stream().filter(r -> PENDING_APPROVAL.contains(r.c.getStatus())).count(),
                all.stream().filter(r -> ExitCase.APPROVED.equals(r.c.getStatus())).count(),
                all.stream().filter(r -> ExitCase.APPROVED.equals(r.c.getStatus()) && r.total > 0 && r.cleared < r.total).count(),
                all.stream().filter(r -> REAL_EXIT.contains(r.c.getStatus()) && !"FINALIZED".equals(r.fnf)).count(),
                all.stream().filter(r -> r.c.getExitedAt() != null && YearMonth.from(r.c.getExitedAt()).equals(YearMonth.from(today))).count());
        List<ReportRow> table = all.stream().filter(r -> matchesTile(r, f.tile(), today)).map(CaseRow::dto).toList();
        return new ExitReport(tiles, table);
    }

    @Transactional(readOnly = true)
    public byte[] export(Filter f) {
        ExitReport r = report(f);
        try (Workbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sheet = wb.createSheet("Exits");
            CellStyle bold = wb.createCellStyle();
            Font font = wb.createFont();
            font.setBold(true);
            bold.setFont(font);
            Row head = sheet.createRow(0);
            for (int i = 0; i < COLUMNS.length; i++) {
                org.apache.poi.ss.usermodel.Cell c = head.createCell(i);
                c.setCellValue(COLUMNS[i]);
                c.setCellStyle(bold);
            }
            int n = 1;
            for (ReportRow x : r.rows()) {
                Row row = sheet.createRow(n++);
                String[] v = {x.employeeName(), x.employeeCode(), x.department(), x.location(), x.exitType(), x.status(), x.reason(),
                        str(x.resignationDate()), str(x.lastWorkingDay()), x.fnfStatus(), x.clearanceCleared() + "/" + x.clearanceTotal()};
                for (int i = 0; i < v.length; i++) row.createCell(i).setCellValue(v[i] == null ? "" : v[i]);
            }
            for (int i = 0; i < COLUMNS.length; i++) sheet.autoSizeColumn(i);
            wb.write(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException("Could not build the Excel export", e);
        }
    }

    private static boolean matchesTile(CaseRow r, String tile, LocalDate today) {
        if (tile == null || tile.isBlank()) return true;
        return switch (tile) {
            case "ACTIVE" -> r.c.isActive();
            case "PENDING_APPROVAL" -> PENDING_APPROVAL.contains(r.c.getStatus());
            case "SERVING_NOTICE" -> ExitCase.APPROVED.equals(r.c.getStatus());
            case "CLEARANCE_PENDING" -> ExitCase.APPROVED.equals(r.c.getStatus()) && r.total > 0 && r.cleared < r.total;
            case "FNF_PENDING" -> REAL_EXIT.contains(r.c.getStatus()) && !"FINALIZED".equals(r.fnf);
            case "EXITED_THIS_MONTH" -> r.c.getExitedAt() != null && YearMonth.from(r.c.getExitedAt()).equals(YearMonth.from(today));
            default -> throw new IllegalArgumentException("Unknown tile " + tile);
        };
    }

    private static String str(LocalDate d) { return d == null ? "" : d.toString(); }

    /** A case with everything the table and tiles need, resolved once. */
    private static final class CaseRow {
        ExitCase c; String name, code, department, location, fnf, reason; int total, cleared;

        ReportRow dto() {
            return new ReportRow(c.getId(), name, code, department, location, c.getExitType(), c.getStatus(), reason,
                    c.getResignationDate(), c.getFinalLwd() != null ? c.getFinalLwd() : c.getCalculatedLwd(), fnf, total, cleared);
        }
    }

    /** The cases that survive every filter except the tile. */
    private List<CaseRow> rows(Filter f) {
        List<ExitCase> cases = caseRepository.findAllByOrderByCreatedAtDesc();
        Map<UUID, Employee> employees = employeeRepository.findAllById(cases.stream().map(ExitCase::getEmployeeUserId).collect(Collectors.toSet()))
                .stream().collect(Collectors.toMap(Employee::getUserId, Function.identity(), (a, b) -> a));
        Map<UUID, ExitFnf> fnf = fnfRepository.findByCaseIdIn(cases.stream().map(ExitCase::getId).toList())
                .stream().collect(Collectors.toMap(ExitFnf::getCaseId, Function.identity(), (a, b) -> a));
        Map<UUID, List<ExitClearanceTask>> tasks = taskRepository.findByCaseIdIn(cases.stream().map(ExitCase::getId).toList())
                .stream().collect(Collectors.groupingBy(ExitClearanceTask::getCaseId));
        List<CaseRow> out = new ArrayList<>();
        for (ExitCase c : cases) {
            Employee e = employees.get(c.getEmployeeUserId());
            CaseRow r = new CaseRow();
            r.c = c;
            r.name = e == null ? "Unknown" : e.getFullName();
            r.code = e == null ? null : e.getEmployeeCode();
            r.department = e == null || e.getDepartment() == null ? null : e.getDepartment().getName();
            r.location = e == null || e.getLocation() == null ? null : e.getLocation().getName();
            ExitFnf x = fnf.get(c.getId());
            r.fnf = x == null ? "NOT_STARTED" : x.getStatus();
            r.reason = c.getReasonCode() != null && !c.getReasonCode().isBlank() ? c.getReasonCode() : c.getReasonCategory();
            List<ExitClearanceTask> t = tasks.getOrDefault(c.getId(), List.of()).stream().filter(k -> !ExitClearanceTask.CANCELLED.equals(k.getStatus())).toList();
            r.total = t.size();
            r.cleared = (int) t.stream().filter(k -> ExitClearanceTask.CLEARED.equals(k.getStatus())).count();
            if (!eq(f.department(), r.department) || !eq(f.location(), r.location)) continue;
            if (!blank(f.exitType()) && !f.exitType().equals(c.getExitType())) continue;
            if (!blank(f.status()) && !f.status().equals(c.getStatus())) continue;
            LocalDate lwd = c.getFinalLwd() != null ? c.getFinalLwd() : c.getCalculatedLwd();
            if (f.from() != null && (lwd == null || lwd.isBefore(f.from()))) continue;
            if (f.to() != null && (lwd == null || lwd.isAfter(f.to()))) continue;
            out.add(r);
        }
        return out;
    }

    private static boolean blank(String s) { return s == null || s.isBlank(); }

    private static boolean eq(String filter, String value) { return blank(filter) || filter.equals(value); }

    // ================================================================== analytics

    @Transactional(readOnly = true)
    public ExitAnalytics analytics(int year) {
        LocalDate today = LocalDate.now();
        List<ExitCase> exits = caseRepository.findAll().stream()
                .filter(c -> REAL_EXIT.contains(c.getStatus()) && c.getFinalLwd() != null).toList();
        Map<UUID, LocalDate> exitDate = new HashMap<>();
        exits.forEach(c -> exitDate.merge(c.getEmployeeUserId(), c.getFinalLwd(), (a, b) -> a.isBefore(b) ? a : b));
        List<Employee> employees = employeeRepository.findAll();

        List<MonthAttrition> months = new ArrayList<>();
        for (int m = 1; m <= 12; m++) {
            YearMonth ym = YearMonth.of(year, m);
            long count = exits.stream().filter(c -> YearMonth.from(c.getFinalLwd()).equals(ym) && !c.getFinalLwd().isAfter(today)).count();
            double opening = headcountOn(ym.atDay(1).minusDays(1), employees, exitDate);
            double closing = headcountOn(ym.atEndOfMonth(), employees, exitDate);
            double avg = (opening + closing) / 2.0;
            months.add(new MonthAttrition(Month.of(m).getDisplayName(TextStyle.SHORT, Locale.ENGLISH), count, avg, attritionPercent(count, avg)));
        }
        List<ExitCase> inYear = exits.stream().filter(c -> c.getFinalLwd().getYear() == year && !c.getFinalLwd().isAfter(today)).toList();
        Map<UUID, Employee> byId = employees.stream().collect(Collectors.toMap(Employee::getUserId, Function.identity(), (a, b) -> a));
        return new ExitAnalytics(year, months,
                count(inYear, c -> { Employee e = byId.get(c.getEmployeeUserId()); return e == null || e.getDepartment() == null ? "Unassigned" : e.getDepartment().getName(); }),
                count(inYear, c -> c.getReasonCode() != null && !c.getReasonCode().isBlank() ? c.getReasonCode() : String.valueOf(c.getReasonCategory())),
                count(inYear, ExitCase::getExitType));
    }

    private static List<CountBy> count(List<ExitCase> cases, Function<ExitCase, String> key) {
        return cases.stream().collect(Collectors.groupingBy(key, Collectors.counting())).entrySet().stream()
                .sorted(Map.Entry.<String, Long>comparingByValue().reversed().thenComparing(Map.Entry.comparingByKey()))
                .map(e -> new CountBy(e.getKey(), e.getValue())).toList();
    }
}
