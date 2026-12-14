package com.nforce.onehr.service;

import com.nforce.onehr.dto.TeamGrowthResponse;
import com.nforce.onehr.dto.TeamGrowthSummary;
import com.nforce.onehr.dto.certificates.EmployeeCertificateResponse;
import com.nforce.onehr.dto.learning.EmployeeLearningEntryResponse;
import com.nforce.onehr.dto.skill.SkillDtos.RatingResponse;
import com.nforce.onehr.dto.skills.EmployeeSkillResponse;
import com.nforce.onehr.entity.Employee;
import com.nforce.onehr.entity.User;
import com.nforce.onehr.repository.EmployeeRepository;
import com.nforce.onehr.repository.UserRepository;
import com.nforce.onehr.security.EffectivePermissionService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Manager's read-only window into a direct report's own Skills tab (Skills & Expertise,
 * Certificates, Learning & Development) — surfaced from My Team, not a new editable surface.
 * Permission is the same DirectReportScopeService guarantee every other "see one of my reports'
 * data" feature in this codebase relies on: current direct reports only, whatever role the caller
 * holds, with talent_skills:VIEW:ALL holders (HR_ADMIN/SUPER_ADMIN by default — the org-wide
 * talent directory already shows them everyone's skills) additionally allowed to widen.
 */
@Service
@RequiredArgsConstructor
public class TeamGrowthService {

    private final UserRepository userRepository;
    private final EmployeeRepository employeeRepository;
    private final DirectReportScopeService directReportScopeService;
    private final EmployeeSkillService skillService;
    private final EmployeeCertificateService certificateService;
    private final EmployeeLearningEntryService learningEntryService;
    private final EffectivePermissionService effectivePermissionService;
    // ONEHR-733: the employee's 1-5 self-ratings (My Skills → Skill ratings) live in a separate
    // table from Skills & Expertise; without these the manager never saw skills added there.
    private final SkillService skillRatingService;

    @Transactional(readOnly = true)
    public TeamGrowthResponse getEmployeeGrowth(String actorEmail, UUID employeeUserId) {
        User actor = userRepository.findByEmail(actorEmail)
                .orElseThrow(() -> new IllegalStateException("Actor not found"));
        boolean isOverride = effectivePermissionService.hasAuthority(actor, "talent_skills:VIEW:ALL");
        // Reporting line is eligibility only: the relationship path also needs skill_ratings:VIEW:TEAM.
        boolean teamViewer = effectivePermissionService.hasAuthority(actor, "skill_ratings:VIEW:TEAM");
        if (!isOverride && !(teamViewer && directReportScopeService.isDirectReport(actorEmail, employeeUserId))) {
            throw new AccessDeniedException("This person is not your direct report");
        }
        String employeeName = employeeRepository.findById(employeeUserId)
                .map(Employee::getFullName)
                .orElseGet(() -> userRepository.findById(employeeUserId).map(User::getEmail).orElse("Unknown"));
        return TeamGrowthResponse.builder()
                .employeeUserId(employeeUserId)
                .employeeName(employeeName)
                .skills(skillService.listForEmployee(employeeUserId))
                .skillRatings(skillRatingService.ratingsForEmployees(List.of(employeeUserId))
                        .getOrDefault(employeeUserId, List.of()))
                .certificates(certificateService.listForEmployee(employeeUserId))
                .learningEntries(learningEntryService.listForEmployee(employeeUserId))
                .build();
    }

    // Powers the Team Performance roster's inline Skills/Certificates/Learning preview — one
    // row per direct report, built from 3 bulk queries total rather than 3-per-employee.
    @Transactional(readOnly = true)
    public List<TeamGrowthSummary> listTeamGrowthSummaries(String actorEmail) {
        // Same rule as getEmployeeGrowth's relationship path: a reporting line is eligibility only.
        User actor = userRepository.findByEmail(actorEmail)
                .orElseThrow(() -> new IllegalStateException("Actor not found"));
        if (!effectivePermissionService.hasAuthority(actor, "skill_ratings:VIEW:TEAM")) {
            throw new AccessDeniedException("Not authorized to view your team's skills");
        }
        List<Employee> reports = directReportScopeService.directReports(actorEmail);
        if (reports.isEmpty()) return List.of();
        List<UUID> ids = reports.stream().map(Employee::getUserId).collect(Collectors.toList());

        Map<UUID, List<EmployeeSkillResponse>> skillsByEmployee = skillService.listForEmployees(ids);
        Map<UUID, List<RatingResponse>> ratingsByEmployee = skillRatingService.ratingsForEmployees(ids);
        Map<UUID, List<EmployeeCertificateResponse>> certsByEmployee = certificateService.listForEmployees(ids);
        Map<UUID, List<EmployeeLearningEntryResponse>> learningByEmployee = learningEntryService.listForEmployees(ids);

        return reports.stream()
                .map(e -> TeamGrowthSummary.builder()
                        .employeeUserId(e.getUserId())
                        .employeeName(e.getFullName())
                        .employeeCode(e.getEmployeeCode())
                        .skills(skillsByEmployee.getOrDefault(e.getUserId(), List.of()))
                        .skillRatings(ratingsByEmployee.getOrDefault(e.getUserId(), List.of()))
                        .certificates(certsByEmployee.getOrDefault(e.getUserId(), List.of()))
                        .learningEntries(learningByEmployee.getOrDefault(e.getUserId(), List.of()))
                        .build())
                .collect(Collectors.toList());
    }
}
