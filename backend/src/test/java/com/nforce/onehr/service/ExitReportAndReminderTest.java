package com.nforce.onehr.service;

import com.nforce.onehr.dto.exit.ExitDtos.ExitAnalytics;
import com.nforce.onehr.dto.exit.ExitDtos.ExitReport;
import com.nforce.onehr.entity.*;
import com.nforce.onehr.repository.*;
import com.nforce.onehr.security.EffectivePermissionService;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.io.ByteArrayInputStream;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/** US-E16 dashboard / attrition and US-E15 reminders. */
class ExitReportAndReminderTest {

    // ================================================================== attrition maths

    @Test
    void attrition_isExitsOverAverageHeadcountTimesHundred() {
        assertEquals(2.5, ExitReportService.attritionPercent(5, 200));
        assertEquals(3.33, ExitReportService.attritionPercent(2, 60));
        assertEquals(0, ExitReportService.attritionPercent(3, 0));
    }

    @Test
    void headcount_countsThoseJoinedAndNotYetGone() {
        Employee a = Employee.builder().userId(UUID.randomUUID()).joiningDate(LocalDate.of(2020, 1, 1)).build();
        Employee b = Employee.builder().userId(UUID.randomUUID()).joiningDate(LocalDate.of(2026, 5, 1)).build();
        Employee c = Employee.builder().userId(UUID.randomUUID()).joiningDate(LocalDate.of(2020, 1, 1)).build();
        Map<UUID, LocalDate> exit = Map.of(c.getUserId(), LocalDate.of(2026, 3, 31));
        assertEquals(2, ExitReportService.headcountOn(LocalDate.of(2026, 3, 30), List.of(a, b, c), exit), "c is still here the day before the LWD");
        assertEquals(1, ExitReportService.headcountOn(LocalDate.of(2026, 3, 31), List.of(a, b, c), exit), "gone at the end of the LWD");
        assertEquals(2, ExitReportService.headcountOn(LocalDate.of(2026, 5, 1), List.of(a, b, c), exit));
    }

    // ================================================================== table, tiles and export

    @org.junit.jupiter.api.Nested
    @ExtendWith(MockitoExtension.class)
    class ReportTests {
        @Mock ExitCaseRepository caseRepository;
        @Mock ExitFnfRepository fnfRepository;
        @Mock ExitClearanceTaskRepository taskRepository;
        @Mock EmployeeRepository employeeRepository;
        @InjectMocks ExitReportService service;

        final UUID e1 = UUID.randomUUID(), e2 = UUID.randomUUID(), e3 = UUID.randomUUID();
        final LocalDate today = LocalDate.now();
        ExitCase serving, pending, exited;

        @BeforeEach
        void setUp() {
            serving = ExitCase.builder().id(UUID.randomUUID()).employeeUserId(e1).status(ExitCase.APPROVED).exitType("RESIGNATION")
                    .reasonCategory("PERSONAL").resignationDate(today).calculatedLwd(today.plusDays(20)).finalLwd(today.plusDays(20)).build();
            pending = ExitCase.builder().id(UUID.randomUUID()).employeeUserId(e2).status(ExitCase.PENDING_MANAGER).exitType("RESIGNATION")
                    .reasonCategory("HEALTH").resignationDate(today).calculatedLwd(today.plusDays(40)).build();
            exited = ExitCase.builder().id(UUID.randomUUID()).employeeUserId(e3).status(ExitCase.COMPLETED).exitType("TERMINATION")
                    .reasonCategory("OTHER").resignationDate(today.minusDays(30)).calculatedLwd(today.minusDays(2)).finalLwd(today.minusDays(2))
                    .exitedAt(LocalDateTime.now()).build();
            lenient().when(caseRepository.findAllByOrderByCreatedAtDesc()).thenReturn(List.of(serving, pending, exited));
            lenient().when(employeeRepository.findAllById(anyCollection())).thenReturn(List.of(
                    emp(e1, "Asha", "Engineering", "Pune"), emp(e2, "Ben", "Sales", "Mumbai"), emp(e3, "Cara", "Engineering", "Pune")));
            lenient().when(fnfRepository.findByCaseIdIn(anyCollection())).thenReturn(List.of());
            lenient().when(taskRepository.findByCaseIdIn(anyCollection())).thenReturn(List.of(
                    ExitClearanceTask.builder().caseId(serving.getId()).status(ExitClearanceTask.PENDING).build(),
                    ExitClearanceTask.builder().caseId(serving.getId()).status(ExitClearanceTask.CLEARED).build()));
        }

        Employee emp(UUID id, String name, String dept, String loc) {
            return Employee.builder().userId(id).fullName(name).employeeCode(name.substring(0, 1)).department(Department.builder().name(dept).build())
                    .location(Location.builder().name(loc).build()).build();
        }

        @Test
        void tilesCountTheFilteredSet_andATileFiltersTheTableToTheSameNumber() {
            ExitReport all = service.report(new ExitReportService.Filter(null, null, null, null, null, null, null));
            assertEquals(3, all.rows().size());
            assertEquals(2, all.tiles().active());
            assertEquals(1, all.tiles().pendingApproval());
            assertEquals(1, all.tiles().servingNotice());
            assertEquals(1, all.tiles().clearancePending());
            assertEquals(2, all.tiles().fnfPending(), "serving and exited cases have no finalized F&F");
            assertEquals(1, all.tiles().exitedThisMonth());

            ExitReport eng = service.report(new ExitReportService.Filter("Engineering", null, null, null, null, null, null));
            assertEquals(2, eng.rows().size());
            assertEquals(1, eng.tiles().active());
            assertEquals(0, eng.tiles().pendingApproval());

            for (String tile : List.of("ACTIVE", "PENDING_APPROVAL", "SERVING_NOTICE", "CLEARANCE_PENDING", "FNF_PENDING", "EXITED_THIS_MONTH")) {
                ExitReport r = service.report(new ExitReportService.Filter(null, null, null, null, null, null, tile));
                long expected = switch (tile) {
                    case "ACTIVE" -> all.tiles().active();
                    case "PENDING_APPROVAL" -> all.tiles().pendingApproval();
                    case "SERVING_NOTICE" -> all.tiles().servingNotice();
                    case "CLEARANCE_PENDING" -> all.tiles().clearancePending();
                    case "FNF_PENDING" -> all.tiles().fnfPending();
                    default -> all.tiles().exitedThisMonth();
                };
                assertEquals(expected, r.rows().size(), tile);
            }
        }

        @Test
        void filtersByTypeStatusLocationAndLwdRange() {
            assertEquals(1, service.report(new ExitReportService.Filter(null, null, "TERMINATION", null, null, null, null)).rows().size());
            assertEquals(1, service.report(new ExitReportService.Filter(null, null, null, ExitCase.PENDING_MANAGER, null, null, null)).rows().size());
            assertEquals(1, service.report(new ExitReportService.Filter(null, "Mumbai", null, null, null, null, null)).rows().size());
            assertEquals(1, service.report(new ExitReportService.Filter(null, null, null, null, today.plusDays(10), today.plusDays(25), null)).rows().size());
        }

        @Test
        void export_containsExactlyTheFilteredRowsAndColumns() throws Exception {
            ExitReportService.Filter f = new ExitReportService.Filter("Engineering", null, null, null, null, null, null);
            byte[] xlsx = service.export(f);
            try (Workbook wb = new XSSFWorkbook(new ByteArrayInputStream(xlsx))) {
                Sheet sheet = wb.getSheetAt(0);
                assertEquals(service.report(f).rows().size(), sheet.getLastRowNum(), "header row plus one row per filtered case");
                assertEquals(ExitReportService.COLUMNS.length, sheet.getRow(0).getLastCellNum());
                assertEquals("Employee", sheet.getRow(0).getCell(0).getStringCellValue());
                List<String> names = List.of(sheet.getRow(1).getCell(0).getStringCellValue(), sheet.getRow(2).getCell(0).getStringCellValue());
                assertTrue(names.containsAll(List.of("Asha", "Cara")));
            }
        }

        @Test
        void analytics_attritionForAMonthIsExitsOverAverageHeadcount() {
            when(caseRepository.findAll()).thenReturn(List.of(serving, pending, exited));
            Employee a = emp(e1, "Asha", "Engineering", "Pune");
            Employee b = emp(e3, "Cara", "Engineering", "Pune");
            a.setJoiningDate(LocalDate.of(2020, 1, 1));
            b.setJoiningDate(LocalDate.of(2020, 1, 1));
            Employee c = emp(UUID.randomUUID(), "Dev", "Sales", "Mumbai");
            c.setJoiningDate(LocalDate.of(2020, 1, 1));
            when(employeeRepository.findAll()).thenReturn(List.of(a, b, c));
            ExitAnalytics an = service.analytics(today.getYear());
            var m = an.byMonth().get(exited.getFinalLwd().getMonthValue() - 1);
            assertEquals(1, m.exits());
            assertEquals(ExitReportService.attritionPercent(m.exits(), m.averageHeadcount()), m.attritionPercent());
            assertEquals(1, an.byType().stream().filter(x -> x.label().equals("TERMINATION")).findFirst().orElseThrow().count());
        }
    }

    // ================================================================== reminders (US-E15)

    @org.junit.jupiter.api.Nested
    @ExtendWith(MockitoExtension.class)
    class ReminderTests {
        @Mock ExitCaseRepository caseRepository;
        @Mock ExitEventRepository eventRepository;
        @Mock ExitClearanceTaskRepository taskRepository;
        @Mock ExitInterviewResponseRepository interviewRepository;
        @Mock EmployeeRepository employeeRepository;
        @Mock EmployeeManagerHistoryRepository historyRepository;
        @Mock EffectivePermissionService permissionService;
        @Mock NotificationService notificationService;
        @InjectMocks ExitReminderService service;

        final UUID emp = UUID.randomUUID(), mgr = UUID.randomUUID(), hr = UUID.randomUUID();
        final LocalDate today = LocalDate.now();

        ExitCase caseWithLwd(LocalDate lwd) {
            ExitCase c = ExitCase.builder().id(UUID.randomUUID()).employeeUserId(emp).approverUserId(mgr).status(ExitCase.APPROVED).finalLwd(lwd).build();
            when(caseRepository.findByStatus(ExitCase.APPROVED)).thenReturn(List.of(c));
            lenient().when(caseRepository.findByStatus(ExitCase.CLEARANCE_COMPLETED)).thenReturn(List.of());
            lenient().when(employeeRepository.findById(emp)).thenReturn(java.util.Optional.of(Employee.builder().userId(emp).fullName("Asha Rao").build()));
            lenient().when(taskRepository.findByCaseIdOrderByCreatedAtAsc(c.getId())).thenReturn(List.of(
                    ExitClearanceTask.builder().department("IT").title("Return laptop").status(ExitClearanceTask.PENDING).build(),
                    ExitClearanceTask.builder().department("HR").title("Documents").status(ExitClearanceTask.CLEARED).build()));
            lenient().when(eventRepository.findByCaseIdOrderByCreatedAtAsc(c.getId())).thenReturn(List.of());
            lenient().when(permissionService.activeUserIdsWithAuthority("exit_management", "APPROVE", "ALL")).thenReturn(Set.of(hr));
            lenient().when(historyRepository.findByManagerUserIdAndEffectiveToIsNull(emp)).thenReturn(List.of());
            return c;
        }

        @Test
        void sevenDaysBefore_employeeManagerAndHrAreToldWhatIsStillPending() {
            caseWithLwd(today.plusDays(7));
            assertEquals(1, service.remind(today));
            verify(notificationService).send(eq(emp), eq("EXIT_LWD_REMINDER"), any(), argThatContains("IT: Return laptop"), any());
            verify(notificationService).send(eq(mgr), eq("EXIT_LWD_REMINDER"), any(), argThatContains("IT: Return laptop"), any());
            verify(notificationService).send(eq(hr), eq("EXIT_LWD_REMINDER"), any(), argThatContains("IT: Return laptop"), any());
        }

        @Test
        void theDayBefore_alsoRemindsAndOtherDaysDoNot() {
            caseWithLwd(today.plusDays(1));
            assertEquals(1, service.remind(today));
            verify(notificationService, times(3)).send(any(), eq("EXIT_LWD_REMINDER"), any(), any(), any());
        }

        @Test
        void noReminderOnAnyOtherDay_andNeverTwice() {
            ExitCase c = caseWithLwd(today.plusDays(5));
            assertEquals(0, service.remind(today));
            c.setFinalLwd(today.plusDays(7));
            when(eventRepository.findByCaseIdOrderByCreatedAtAsc(c.getId())).thenReturn(List.of(ExitEvent.builder().event("REMINDER_7").build()));
            assertEquals(0, service.remind(today));
            verifyNoInteractions(notificationService);
        }

        @Test
        void sevenDaysBefore_hrIsAskedToAssignANewManagerWhenThereAreReportees() {
            caseWithLwd(today.plusDays(7));
            when(historyRepository.findByManagerUserIdAndEffectiveToIsNull(emp)).thenReturn(List.of(EmployeeManagerHistory.builder().employeeUserId(UUID.randomUUID()).build()));
            service.remind(today);
            verify(notificationService).send(eq(hr), eq("EXIT_REPORTEES_UNASSIGNED"), any(), any(), any());
        }

        private static String argThatContains(String part) {
            return org.mockito.ArgumentMatchers.contains(part);
        }
    }

    // ================================================================== notification routing (US-E15)

    @org.junit.jupiter.api.Nested
    @ExtendWith(MockitoExtension.class)
    class HookTests {
        @Mock ExitCaseRepository caseRepository;
        @Mock EmployeeRepository employeeRepository;
        @Mock UserRepository userRepository;
        @Mock EmailService emailService;
        @InjectMocks ExitNotificationHook hook;

        final UUID id = UUID.randomUUID();

        @Test
        void anAbscondingEmployeeIsNotNotified_butARejectedAbscondingCaseDoesNotSilenceThem() {
            when(caseRepository.findByEmployeeUserIdOrderByCreatedAtDesc(id)).thenReturn(
                    List.of(ExitCase.builder().exitType("ABSCONDING").status(ExitCase.APPROVED).build()));
            assertFalse(hook.allow(id));
            when(caseRepository.findByEmployeeUserIdOrderByCreatedAtDesc(id)).thenReturn(
                    List.of(ExitCase.builder().exitType("ABSCONDING").status(ExitCase.WITHDRAWN).build()));
            assertTrue(hook.allow(id));
        }

        @Test
        void aCurrentEmployeeIsEmailedAtWork_anExitedOneAtTheirPersonalAddress() {
            User u = User.builder().id(id).email("asha@work.com").build();
            Employee e = Employee.builder().userId(id).fullName("Asha Rao").personalEmail("asha@home.com").build();
            when(userRepository.findById(id)).thenReturn(java.util.Optional.of(u));
            when(employeeRepository.findById(id)).thenReturn(java.util.Optional.of(e));
            hook.email(id, "Title", "Message");
            verify(emailService).sendExitEmail("asha@work.com", "Asha Rao", "Title", "Title", "Message");

            e.setExitedAt(LocalDateTime.now());
            hook.email(id, "Title", "Message");
            verify(emailService).sendExitEmail("asha@home.com", "Asha Rao", "Title", "Title", "Message");
            verify(emailService, never()).sendExitEmail(eq("asha@work.com"), any(), any(), any(), any(), any());
        }

        @Test
        void anExitedEmployeeWithNoPersonalEmailGetsNothingAtWork() {
            when(userRepository.findById(id)).thenReturn(java.util.Optional.of(User.builder().id(id).email("asha@work.com").build()));
            when(employeeRepository.findById(id)).thenReturn(java.util.Optional.of(
                    Employee.builder().userId(id).fullName("Asha").exitedAt(LocalDateTime.now()).build()));
            hook.email(id, "T", "M");
            verifyNoInteractions(emailService);
        }

        @Test
        void onlyExitNotificationsAreRouted() {
            assertTrue(ExitNotificationHook.applies("EXIT_APPROVED"));
            assertFalse(ExitNotificationHook.applies("LEAVE_APPROVED"));
            assertFalse(ExitNotificationHook.applies(null));
        }
    }
}
