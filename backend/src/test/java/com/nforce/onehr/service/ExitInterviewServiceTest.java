package com.nforce.onehr.service;

import com.nforce.onehr.dto.exit.ExitDtos.*;
import com.nforce.onehr.entity.*;
import com.nforce.onehr.repository.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** US-E10: exit interview window, locking and anonymous aggregation. */
@ExtendWith(MockitoExtension.class)
class ExitInterviewServiceTest {

    @Mock private ExitCaseRepository caseRepository;
    @Mock private ExitEventRepository eventRepository;
    @Mock private ExitSettingsRepository settingsRepository;
    @Mock private ExitInterviewQuestionRepository questionRepository;
    @Mock private ExitInterviewResponseRepository responseRepository;
    @Mock private ExitInterviewAnswerRepository answerRepository;
    @Mock private ExitClearanceService clearanceService;
    @Mock private UserRepository userRepository;
    @Mock private AuditService auditService;
    @InjectMocks private ExitInterviewService service;

    private final UUID empId = UUID.randomUUID();
    private ExitCase exit;
    private ExitInterviewQuestion rating;
    private ExitInterviewQuestion text;

    @BeforeEach
    void setUp() {
        User u = User.builder().id(empId).email("emp@x.com").active(true).build();
        lenient().when(userRepository.findByEmail("emp@x.com")).thenReturn(Optional.of(u));
        exit = ExitCase.builder().id(UUID.randomUUID()).employeeUserId(empId).status(ExitCase.APPROVED)
                .finalLwd(LocalDate.now().plusDays(3)).build();
        lenient().when(caseRepository.findFirstByEmployeeUserIdAndStatusIn(eq(empId), anyCollection())).thenReturn(Optional.of(exit));
        lenient().when(settingsRepository.findById(ExitSettings.SINGLETON_ID)).thenReturn(Optional.of(ExitSettings.builder().build()));
        rating = ExitInterviewQuestion.builder().id(UUID.randomUUID()).kind("RATING").category("MANAGER").prompt("Manager").required(true).active(true).build();
        text = ExitInterviewQuestion.builder().id(UUID.randomUUID()).kind("TEXT").prompt("Why leave?").required(false).active(true).build();
        lenient().when(questionRepository.findByActiveTrueOrderByPositionAsc()).thenReturn(List.of(rating, text));
        lenient().when(responseRepository.findByCaseId(exit.getId())).thenReturn(Optional.empty());
        lenient().when(responseRepository.save(any(ExitInterviewResponse.class))).thenAnswer(i -> {
            ExitInterviewResponse r = i.getArgument(0);
            r.setId(UUID.randomUUID());
            return r;
        });
    }

    @Test
    void windowOpensSevenDaysBeforeTheLwd() {
        assertEquals("OPEN", service.state("emp@x.com").state());
        exit.setFinalLwd(LocalDate.now().plusDays(20));
        InterviewState s = service.state("emp@x.com");
        assertEquals("NOT_OPEN", s.state());
        assertEquals(LocalDate.now().plusDays(13), s.opensOn());
        assertTrue(s.questions().isEmpty());
    }

    @Test
    void noApprovedExitMeansNoInterview() {
        when(caseRepository.findFirstByEmployeeUserIdAndStatusIn(eq(empId), anyCollection())).thenReturn(Optional.empty());
        assertEquals("UNAVAILABLE", service.state("emp@x.com").state());
    }

    @Test
    void submit_locksTheAnswersAndCompletesTheHrClearanceTask() {
        InterviewState s = service.submit(new SubmitInterviewRequest(List.of(new AnswerInput(rating.getId(), 4, null))), "emp@x.com");
        verify(answerRepository).saveAll(any());
        verify(clearanceService).autoComplete(exit, ExitClearanceTask.KEY_EXIT_INTERVIEW, empId);
        assertNotNull(s);
    }

    @Test
    void submit_twiceIsRefused() {
        when(responseRepository.findByCaseId(exit.getId())).thenReturn(Optional.of(
                ExitInterviewResponse.builder().id(UUID.randomUUID()).caseId(exit.getId()).build()));
        SubmitInterviewRequest req = new SubmitInterviewRequest(List.of(new AnswerInput(rating.getId(), 5, null)));
        assertThrows(IllegalStateException.class, () -> service.submit(req, "emp@x.com"));
    }

    @Test
    void submit_beforeTheWindowOpensIsRefused() {
        exit.setFinalLwd(LocalDate.now().plusDays(30));
        SubmitInterviewRequest req = new SubmitInterviewRequest(List.of(new AnswerInput(rating.getId(), 5, null)));
        assertThrows(IllegalStateException.class, () -> service.submit(req, "emp@x.com"));
    }

    @Test
    void submit_requiresTheMandatoryQuestions() {
        SubmitInterviewRequest req = new SubmitInterviewRequest(List.of());
        assertThrows(IllegalArgumentException.class, () -> service.submit(req, "emp@x.com"));
    }

    private List<ExitInterviewResponse> responses(int n) {
        List<ExitInterviewResponse> out = new java.util.ArrayList<>();
        for (int i = 0; i < n; i++) out.add(ExitInterviewResponse.builder().id(UUID.randomUUID()).caseId(UUID.randomUUID()).build());
        return out;
    }

    @Test
    void summary_isHiddenBelowThreeResponsesSoNoOneCanBeIdentified() {
        when(responseRepository.findAll()).thenReturn(responses(2));
        InterviewSummary s = service.summary();
        assertTrue(s.hidden());
        assertEquals(2, s.responses());
        assertTrue(s.questions().isEmpty());
    }

    @Test
    void summary_aggregatesFromThreeResponsesWithNoNamesOrCaseIds() {
        List<ExitInterviewResponse> rs = responses(3);
        when(responseRepository.findAll()).thenReturn(rs);
        when(questionRepository.findAllByOrderByPositionAsc()).thenReturn(List.of(rating, text));
        List<ExitInterviewAnswer> answers = new java.util.ArrayList<>();
        int[] scores = {5, 4, 3};
        for (int i = 0; i < 3; i++) {
            answers.add(ExitInterviewAnswer.builder().responseId(rs.get(i).getId()).questionId(rating.getId()).rating(scores[i]).build());
            answers.add(ExitInterviewAnswer.builder().responseId(rs.get(i).getId()).questionId(text.getId()).answerText("Growth " + i).build());
        }
        when(answerRepository.findByResponseIdIn(anyCollection())).thenReturn(answers);
        InterviewSummary s = service.summary();
        assertFalse(s.hidden());
        assertEquals(3, s.responses());
        assertEquals(4.0, s.questions().get(0).average());
        assertEquals(3, s.questions().get(1).comments().size());
        rs.forEach(r -> assertFalse(s.toString().contains(r.getCaseId().toString())));
    }

    @Test
    void summary_hidesAnOptionalQuestionAnsweredByFewerThanThree() {
        List<ExitInterviewResponse> rs = responses(3);
        when(responseRepository.findAll()).thenReturn(rs);
        when(questionRepository.findAllByOrderByPositionAsc()).thenReturn(List.of(rating, text));
        when(answerRepository.findByResponseIdIn(anyCollection())).thenReturn(List.of(
                ExitInterviewAnswer.builder().responseId(rs.get(0).getId()).questionId(rating.getId()).rating(5).build(),
                ExitInterviewAnswer.builder().responseId(rs.get(1).getId()).questionId(rating.getId()).rating(5).build(),
                ExitInterviewAnswer.builder().responseId(rs.get(2).getId()).questionId(rating.getId()).rating(5).build(),
                ExitInterviewAnswer.builder().responseId(rs.get(0).getId()).questionId(text.getId()).answerText("Only one says this").build()));
        InterviewSummary s = service.summary();
        assertTrue(s.questions().get(1).comments().isEmpty());
        assertEquals(1, s.questions().get(1).answered());
    }
}
