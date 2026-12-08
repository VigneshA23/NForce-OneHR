package com.nforce.onehr.service;

import com.nforce.onehr.dto.exit.ExitDtos.AnswerInput;
import com.nforce.onehr.dto.exit.ExitDtos.AnsweredQuestion;
import com.nforce.onehr.dto.exit.ExitDtos.InterviewResponseDto;
import com.nforce.onehr.dto.exit.ExitDtos.InterviewState;
import com.nforce.onehr.dto.exit.ExitDtos.InterviewSummary;
import com.nforce.onehr.dto.exit.ExitDtos.QuestionDto;
import com.nforce.onehr.dto.exit.ExitDtos.QuestionInput;
import com.nforce.onehr.dto.exit.ExitDtos.QuestionSummary;
import com.nforce.onehr.dto.exit.ExitDtos.SubmitInterviewRequest;
import com.nforce.onehr.entity.ExitCase;
import com.nforce.onehr.entity.ExitClearanceTask;
import com.nforce.onehr.entity.ExitEvent;
import com.nforce.onehr.entity.ExitInterviewAnswer;
import com.nforce.onehr.entity.ExitInterviewQuestion;
import com.nforce.onehr.entity.ExitInterviewResponse;
import com.nforce.onehr.entity.ExitSettings;
import com.nforce.onehr.entity.User;
import com.nforce.onehr.repository.ExitCaseRepository;
import com.nforce.onehr.repository.ExitEventRepository;
import com.nforce.onehr.repository.ExitInterviewAnswerRepository;
import com.nforce.onehr.repository.ExitInterviewQuestionRepository;
import com.nforce.onehr.repository.ExitInterviewResponseRepository;
import com.nforce.onehr.repository.ExitSettingsRepository;
import com.nforce.onehr.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * US-E10: the exit interview. Rating (1-5) and open-text questions, open from {@code LWD - N days}. The employee
 * submits once; the answers are then locked and the HR "Exit interview" clearance task completes. Answers are
 * readable only through {@code exit_management} endpoints (HR) - never through the manager's team endpoints - and the
 * summary for analytics carries no names or case ids.
 */
@Service
@RequiredArgsConstructor
public class ExitInterviewService {

    /** Aggregated results need at least this many responses (US-E16). */
    static final int MIN_GROUP = 3;
    private static final List<String> LIVE = List.of(ExitCase.APPROVED, ExitCase.CLEARANCE_COMPLETED);

    private final ExitCaseRepository caseRepository;
    private final ExitEventRepository eventRepository;
    private final ExitSettingsRepository settingsRepository;
    private final ExitInterviewQuestionRepository questionRepository;
    private final ExitInterviewResponseRepository responseRepository;
    private final ExitInterviewAnswerRepository answerRepository;
    private final ExitClearanceService clearanceService;
    private final UserRepository userRepository;
    private final AuditService auditService;

    // ================================================================== employee

    /** What the employee sees: UNAVAILABLE, NOT_OPEN, OPEN (with the questions) or SUBMITTED. */
    @Transactional(readOnly = true)
    public InterviewState state(String email) {
        User me = user(email);
        Optional<ExitCase> c = caseRepository.findFirstByEmployeeUserIdAndStatusIn(me.getId(), LIVE);
        if (c.isEmpty() || c.get().getFinalLwd() == null) return new InterviewState("UNAVAILABLE", null, null, List.of());
        return stateOf(c.get());
    }

    InterviewState stateOf(ExitCase c) {
        LocalDate opens = c.getFinalLwd().minusDays(settings().getInterviewWindowDays());
        Optional<ExitInterviewResponse> done = responseRepository.findByCaseId(c.getId());
        if (done.isPresent()) return new InterviewState("SUBMITTED", opens, done.get().getSubmittedAt(), List.of());
        if (LocalDate.now().isBefore(opens)) return new InterviewState("NOT_OPEN", opens, null, List.of());
        return new InterviewState("OPEN", opens, null, questionRepository.findByActiveTrueOrderByPositionAsc().stream().map(this::dto).toList());
    }

    @Transactional
    public InterviewState submit(SubmitInterviewRequest req, String email) {
        User me = user(email);
        ExitCase c = caseRepository.findFirstByEmployeeUserIdAndStatusIn(me.getId(), LIVE)
                .orElseThrow(() -> new IllegalStateException("You have no approved exit, so there is no exit interview to fill in"));
        InterviewState s = stateOf(c);
        if ("SUBMITTED".equals(s.state())) throw new IllegalStateException("You have already submitted your exit interview. Your answers are locked.");
        if (!"OPEN".equals(s.state())) throw new IllegalStateException("The exit interview opens on " + s.opensOn());

        Map<UUID, ExitInterviewQuestion> questions = questionRepository.findByActiveTrueOrderByPositionAsc().stream()
                .collect(Collectors.toMap(ExitInterviewQuestion::getId, q -> q));
        Map<UUID, AnswerInput> given = new HashMap<>();
        for (AnswerInput a : req.answers()) {
            if (!questions.containsKey(a.questionId())) throw new IllegalArgumentException("Unknown question in the answers");
            given.put(a.questionId(), a);
        }
        List<ExitInterviewAnswer> rows = new ArrayList<>();
        for (ExitInterviewQuestion q : questions.values()) {
            AnswerInput a = given.get(q.getId());
            boolean rating = ExitInterviewQuestion.RATING.equals(q.getKind());
            boolean empty = a == null || (rating ? a.rating() == null : a.text() == null || a.text().isBlank());
            if (empty) {
                if (q.isRequired()) throw new IllegalArgumentException("Please answer: " + q.getPrompt());
                continue;
            }
            rows.add(ExitInterviewAnswer.builder().questionId(q.getId())
                    .rating(rating ? a.rating() : null).answerText(rating ? null : a.text().trim()).build());
        }
        ExitInterviewResponse response = responseRepository.save(ExitInterviewResponse.builder().caseId(c.getId()).build());
        rows.forEach(r -> r.setResponseId(response.getId()));
        answerRepository.saveAll(rows);

        eventRepository.save(ExitEvent.builder().caseId(c.getId()).event("INTERVIEW_SUBMITTED")
                .note("Exit interview submitted").actorId(me.getId()).build());
        auditService.log(me.getId(), "EXIT_INTERVIEW_SUBMITTED", c.getId());
        clearanceService.autoComplete(c, ExitClearanceTask.KEY_EXIT_INTERVIEW, me.getId());
        return stateOf(c);
    }

    // ================================================================== HR

    /** One employee's answers; only reachable through an exit_management endpoint. Null until submitted. */
    @Transactional(readOnly = true)
    public InterviewResponseDto forCase(UUID caseId) {
        caseRepository.findById(caseId).orElseThrow(() -> new NoSuchElementException("Exit case not found"));
        ExitInterviewResponse r = responseRepository.findByCaseId(caseId).orElse(null);
        if (r == null) return null;
        Map<UUID, ExitInterviewQuestion> questions = questionRepository.findAll().stream().collect(Collectors.toMap(ExitInterviewQuestion::getId, q -> q));
        List<AnsweredQuestion> answers = answerRepository.findByResponseId(r.getId()).stream()
                .filter(a -> questions.containsKey(a.getQuestionId()))
                .sorted(java.util.Comparator.comparingInt(a -> questions.get(a.getQuestionId()).getPosition()))
                .map(a -> {
                    ExitInterviewQuestion q = questions.get(a.getQuestionId());
                    return new AnsweredQuestion(q.getPrompt(), q.getKind(), q.getCategory(), a.getRating(), a.getAnswerText());
                }).toList();
        return new InterviewResponseDto(r.getSubmittedAt(), answers);
    }

    /** Averages, distributions and anonymous comments across every submitted interview. */
    @Transactional(readOnly = true)
    public InterviewSummary summary() {
        List<ExitInterviewResponse> responses = responseRepository.findAll();
        // Privacy: with fewer than MIN_GROUP interviews any answer could be traced to one person, so none is shown.
        if (responses.size() < MIN_GROUP) return new InterviewSummary(responses.size(), true, MIN_GROUP, List.of());
        Set<UUID> ids = responses.stream().map(ExitInterviewResponse::getId).collect(Collectors.toSet());
        List<ExitInterviewAnswer> answers = ids.isEmpty() ? List.of() : answerRepository.findByResponseIdIn(ids);
        Map<UUID, List<ExitInterviewAnswer>> byQuestion = answers.stream().collect(Collectors.groupingBy(ExitInterviewAnswer::getQuestionId));
        List<QuestionSummary> out = new ArrayList<>();
        for (ExitInterviewQuestion q : questionRepository.findAllByOrderByPositionAsc()) {
            List<ExitInterviewAnswer> list = byQuestion.getOrDefault(q.getId(), List.of());
            if (!q.isActive() && list.isEmpty()) continue;
            if (ExitInterviewQuestion.RATING.equals(q.getKind())) {
                Map<Integer, Long> dist = new TreeMap<>();
                for (int i = 1; i <= 5; i++) dist.put(i, 0L);
                list.stream().filter(a -> a.getRating() != null).forEach(a -> dist.merge(a.getRating(), 1L, Long::sum));
                long n = dist.values().stream().mapToLong(Long::longValue).sum();
                Double avg = n == 0 ? null : Math.round(dist.entrySet().stream().mapToDouble(e -> e.getKey() * e.getValue()).sum() / n * 100.0) / 100.0;
                if (n < MIN_GROUP) { out.add(new QuestionSummary(q.getPrompt(), q.getKind(), q.getCategory(), n, null, Map.of(), List.of())); continue; }
                out.add(new QuestionSummary(q.getPrompt(), q.getKind(), q.getCategory(), n, avg, dist, List.of()));
            } else {
                List<String> comments = list.stream().map(ExitInterviewAnswer::getAnswerText).filter(t -> t != null && !t.isBlank())
                        .collect(Collectors.toCollection(ArrayList::new));
                Collections.shuffle(comments); // no ordering that could line a comment up with a submission time
                int answered = comments.size();
                if (answered < MIN_GROUP) comments.clear(); // a lone free-text comment is identifying
                out.add(new QuestionSummary(q.getPrompt(), q.getKind(), q.getCategory(), answered, null, Map.of(), comments));
            }
        }
        return new InterviewSummary(responses.size(), false, MIN_GROUP, out);
    }

    // ================================================================== configuration

    @Transactional(readOnly = true)
    public List<QuestionDto> questions() {
        return questionRepository.findAllByOrderByPositionAsc().stream().map(this::dto).toList();
    }

    /**
     * Replaces the question list. Questions that already have answers are kept (matched by id) so past interviews
     * still read correctly; they can be deactivated but not deleted.
     */
    @Transactional
    public List<QuestionDto> saveQuestions(List<QuestionInput> items, String email) {
        User actor = user(email);
        Map<UUID, ExitInterviewQuestion> existing = questionRepository.findAll().stream().collect(Collectors.toMap(ExitInterviewQuestion::getId, q -> q));
        Set<UUID> kept = new java.util.HashSet<>();
        int position = 10;
        for (QuestionInput i : items) {
            ExitInterviewQuestion q = i.id() != null && existing.containsKey(i.id()) ? existing.get(i.id()) : new ExitInterviewQuestion();
            q.setKind(i.kind());
            q.setCategory(ExitInterviewQuestion.RATING.equals(i.kind()) && i.category() != null && !i.category().isBlank() ? i.category().trim().toUpperCase() : null);
            q.setPrompt(i.prompt().trim());
            q.setRequired(i.required());
            q.setActive(i.active());
            q.setPosition(position);
            position += 10;
            kept.add(questionRepository.save(q).getId());
        }
        Set<UUID> answered = answerRepository.findAll().stream().map(ExitInterviewAnswer::getQuestionId).collect(Collectors.toSet());
        for (ExitInterviewQuestion q : existing.values()) {
            if (kept.contains(q.getId())) continue;
            if (answered.contains(q.getId())) { q.setActive(false); questionRepository.save(q); }
            else questionRepository.delete(q);
        }
        auditService.log(actor.getId(), "EXIT_INTERVIEW_QUESTIONS_UPDATED", actor.getId());
        return questions();
    }

    private QuestionDto dto(ExitInterviewQuestion q) {
        return new QuestionDto(q.getId(), q.getPosition(), q.getKind(), q.getCategory(), q.getPrompt(), q.isRequired(), q.isActive());
    }

    private ExitSettings settings() {
        return settingsRepository.findById(ExitSettings.SINGLETON_ID).orElseGet(() -> ExitSettings.builder().build());
    }

    private User user(String email) {
        return userRepository.findByEmail(email).orElseThrow(() -> new NoSuchElementException("User not found"));
    }
}
