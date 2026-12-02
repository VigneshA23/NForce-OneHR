package com.nforce.onehr.service;

import com.lowagie.text.pdf.PdfReader;
import com.lowagie.text.pdf.parser.PdfTextExtractor;
import com.nforce.onehr.dto.exit.ExitDtos.*;
import com.nforce.onehr.entity.*;
import com.nforce.onehr.repository.*;
import com.nforce.onehr.security.EffectivePermissionService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.access.AccessDeniedException;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/** US-E12: letters, the override rule, and that the PDF states exactly what the employee master and approved LWD say. */
@ExtendWith(MockitoExtension.class)
class ExitDocumentServiceTest {

    @Mock private ExitDocumentRepository documentRepository;
    @Mock private ExitCaseRepository caseRepository;
    @Mock private ExitEventRepository eventRepository;
    @Mock private ExitFnfRepository fnfRepository;
    @Mock private ExitFnfService fnfService;
    @Mock private EmployeeRepository employeeRepository;
    @Mock private EmployeeCompensationRepository compensationRepository;
    @Mock private PayGroupRepository payGroupRepository;
    @Mock private PayslipSettingsService payslipSettingsService;
    @Mock private UserRepository userRepository;
    @Mock private EffectivePermissionService permissionService;
    @Mock private EmailService emailService;
    @Mock private NotificationService notificationService;
    @Mock private AuditService auditService;
    @InjectMocks private ExitDocumentService service;

    private final UUID empId = UUID.randomUUID();
    private final UUID hrId = UUID.randomUUID();
    private final LocalDate lwd = LocalDate.of(2026, 3, 15);
    private ExitCase exit;
    private Employee emp;

    @BeforeEach
    void setUp() {
        exit = ExitCase.builder().id(UUID.randomUUID()).employeeUserId(empId).status(ExitCase.CLEARANCE_COMPLETED).exitType("RESIGNATION")
                .finalLwd(lwd).personalEmail("asha@home.com").build();
        emp = Employee.builder().userId(empId).fullName("Asha Rao").employeeCode("E1").joiningDate(LocalDate.of(2020, 6, 1))
                .designation(Designation.builder().title("Senior Engineer").build()).department(Department.builder().name("Engineering").build()).build();
        lenient().when(caseRepository.findById(exit.getId())).thenReturn(Optional.of(exit));
        lenient().when(employeeRepository.findById(empId)).thenReturn(Optional.of(emp));
        lenient().when(employeeRepository.findById(hrId)).thenReturn(Optional.empty());
        lenient().when(userRepository.findByEmail("hr@x.com")).thenReturn(Optional.of(User.builder().id(hrId).email("hr@x.com").build()));
        lenient().when(userRepository.findByEmail("emp@x.com")).thenReturn(Optional.of(User.builder().id(empId).email("emp@x.com").build()));
        lenient().when(documentRepository.findByCaseIdAndDocType(any(), any())).thenReturn(Optional.empty());
        lenient().when(documentRepository.findByCaseIdOrderByGeneratedAtAsc(exit.getId())).thenReturn(List.of());
        lenient().when(fnfService.sheet(exit.getId())).thenReturn(new FnfSheetDto(exit.getId(), "Asha Rao", "E1", lwd, "FINALIZED", true,
                List.of(), List.of(), BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, false, "Net Payable to Employee", lwd, null, null, 0, null, false, false, List.of()));
    }

    private void finalized(boolean yes) {
        ExitFnf f = ExitFnf.builder().caseId(exit.getId()).status(yes ? ExitFnf.FINALIZED : ExitFnf.DRAFT).build();
        lenient().when(fnfRepository.findByCaseId(exit.getId())).thenReturn(Optional.of(f));
    }

    private static String text(byte[] pdf) throws Exception {
        PdfReader r = new PdfReader(pdf);
        return new PdfTextExtractor(r).getTextFromPage(1);
    }

    // ---------------------------------------------------------------- the PDF matches the master data

    @Test
    void relievingLetter_statesTheNameIdDesignationJoiningAndApprovedLwdExactly() throws Exception {
        ExitDocumentService.LetterData d = service.letterData(exit, emp, "Priya HR");
        String t = text(ExitDocumentService.renderRelieving(d));
        assertTrue(t.contains("Asha Rao"));
        assertTrue(t.contains("E1"));
        assertTrue(t.contains("Senior Engineer"));
        assertTrue(t.contains("Engineering"));
        assertTrue(t.contains("01 June 2020"), "date of joining from the employee master");
        assertTrue(t.contains("15 March 2026"), "the approved last working day");
        assertTrue(t.contains("Priya HR"), "signed by HR");
    }

    @Test
    void experienceLetter_coversJoiningToTheLastWorkingDay() throws Exception {
        String t = text(ExitDocumentService.renderExperience(service.letterData(exit, emp, "Priya HR")));
        assertTrue(t.contains("01 June 2020"));
        assertTrue(t.contains("15 March 2026"));
    }

    // ---------------------------------------------------------------- when letters can be generated

    @Test
    void lettersAreBlockedUntilClearanceIsCompleteAndTheFnfIsFinalized() {
        finalized(false);
        assertFalse(service.state(exit.getId()).canGenerate());
        assertThrows(IllegalStateException.class, () -> service.generate(exit.getId(), new GenerateLettersRequest(true, null), "hr@x.com"));
        finalized(true);
        exit.setStatus(ExitCase.APPROVED);
        assertFalse(service.state(exit.getId()).canGenerate());
        exit.setStatus(ExitCase.CLEARANCE_COMPLETED);
        assertTrue(service.state(exit.getId()).canGenerate());
    }

    @Test
    void generate_createsBothLettersAndEmailsThemToThePersonalAddress() {
        finalized(true);
        service.generate(exit.getId(), new GenerateLettersRequest(true, null), "hr@x.com");
        ArgumentCaptor<ExitDocument> saved = ArgumentCaptor.forClass(ExitDocument.class);
        verify(documentRepository, atLeastOnce()).save(saved.capture());
        List<String> types = saved.getAllValues().stream().map(ExitDocument::getDocType).distinct().toList();
        assertTrue(types.contains(ExitDocument.RELIEVING) && types.contains(ExitDocument.EXPERIENCE) && types.contains(ExitDocument.FNF_STATEMENT));
        verify(emailService).sendExitDocumentsEmail(eq("asha@home.com"), eq("Asha Rao"), anyMap());
        verify(notificationService).send(eq(empId), eq("EXIT_LETTERS_READY"), any(), any(), any());
    }

    @Test
    void absconding_hasNoExperienceLetterByDefault_andOverridingNeedsAReason() {
        finalized(true);
        exit.setExitType("ABSCONDING");
        assertTrue(service.state(exit.getId()).experienceNeedsOverride());
        assertThrows(IllegalArgumentException.class, () -> service.generate(exit.getId(), new GenerateLettersRequest(true, " "), "hr@x.com"));

        service.generate(exit.getId(), new GenerateLettersRequest(false, null), "hr@x.com");
        ArgumentCaptor<ExitDocument> saved = ArgumentCaptor.forClass(ExitDocument.class);
        verify(documentRepository, atLeastOnce()).save(saved.capture());
        assertTrue(saved.getAllValues().stream().noneMatch(d -> ExitDocument.EXPERIENCE.equals(d.getDocType())));
        verify(emailService, never()).sendExitDocumentsEmail(any(), any(), anyMap());
    }

    @Test
    void terminated_experienceLetterWithAnOverrideRecordsTheReason() {
        finalized(true);
        exit.setExitType("TERMINATION");
        service.generate(exit.getId(), new GenerateLettersRequest(true, "Agreed in settlement"), "hr@x.com");
        ArgumentCaptor<ExitDocument> saved = ArgumentCaptor.forClass(ExitDocument.class);
        verify(documentRepository, atLeastOnce()).save(saved.capture());
        ExitDocument exp = saved.getAllValues().stream().filter(d -> ExitDocument.EXPERIENCE.equals(d.getDocType())).findFirst().orElseThrow();
        assertEquals("Agreed in settlement", exp.getOverrideReason());
    }

    // ---------------------------------------------------------------- access

    @Test
    void anEmployeeCanDownloadTheirOwnDocumentButNotSomeoneElses() {
        ExitDocument d = ExitDocument.builder().id(UUID.randomUUID()).caseId(exit.getId()).docType(ExitDocument.RELIEVING).fileName("r.pdf").content(new byte[]{1}).build();
        when(documentRepository.findById(d.getId())).thenReturn(Optional.of(d));
        assertEquals("r.pdf", service.download(d.getId(), "emp@x.com").name());

        UUID otherId = UUID.randomUUID();
        when(userRepository.findByEmail("other@x.com")).thenReturn(Optional.of(User.builder().id(otherId).email("other@x.com").build()));
        assertThrows(AccessDeniedException.class, () -> service.download(d.getId(), "other@x.com"));
    }
}
