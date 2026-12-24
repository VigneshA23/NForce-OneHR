package com.nforce.onehr.controller;

import com.nforce.onehr.dto.probation.ProbationDtos.*;
import com.nforce.onehr.service.ProbationService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.time.LocalDate;
import java.util.UUID;

/** Probation management: policy settings, the HR probation list and per-employee actions. */
@RestController
@RequestMapping("/api/probation")
@RequiredArgsConstructor
public class ProbationController {

    /**
     * Who may read probation data. The probation list lives on the Onboarding page, so whoever runs
     * onboarding org-wide sees it as well as whoever sees the whole employee master. An HR Admin
     * role tightened to employees:VIEW:TEAM would otherwise lose the module altogether.
     */
    static final String CAN_VIEW = "hasAuthority('employees:VIEW:ALL') or hasAuthority('onboarding:VIEW:ALL')";

    private final ProbationService probationService;

    @GetMapping("/settings")
    @PreAuthorize(CAN_VIEW + " or hasAuthority('user_management:CREATE:ALL')")
    public SettingsDto settings() {
        return probationService.settings();
    }

    @PutMapping("/settings")
    @PreAuthorize("hasAuthority('employees:EDIT:ALL')")
    public SettingsDto updateSettings(@Valid @RequestBody UpdateSettingsRequest req, Principal principal) {
        return probationService.updateSettings(req, principal.getName());
    }

    /** The policy's end date for a new joiner — used by the Add Employee wizard. */
    @GetMapping("/default-end-date")
    @PreAuthorize(CAN_VIEW + " or hasAuthority('employees:CREATE:ALL') or hasAuthority('user_management:CREATE:ALL')")
    public DefaultEndDate defaultEndDate(@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate joiningDate,
                                         @RequestParam(required = false) String employmentType) {
        return probationService.defaultFor(joiningDate, employmentType);
    }

    /** filter: ACTIVE (default), ENDING_SOON, OVERDUE, CONFIRMED, NOT_SET, ALL. */
    @GetMapping("/employees")
    @PreAuthorize(CAN_VIEW)
    public ListResponse list(@RequestParam(required = false) String filter) {
        return probationService.list(filter);
    }

    @GetMapping("/employees/{userId}")
    @PreAuthorize(CAN_VIEW)
    public Detail detail(@PathVariable UUID userId) {
        return probationService.detail(userId);
    }

    @PutMapping("/employees/{userId}")
    @PreAuthorize("hasAuthority('employees:EDIT:ALL')")
    public Detail setEndDate(@PathVariable UUID userId, @Valid @RequestBody SetRequest req, Principal principal) {
        return probationService.setEndDate(userId, req, principal.getName());
    }

    @PostMapping("/employees/{userId}/extend")
    @PreAuthorize("hasAuthority('employees:EDIT:ALL')")
    public Detail extend(@PathVariable UUID userId, @Valid @RequestBody ExtendRequest req, Principal principal) {
        return probationService.extend(userId, req, principal.getName());
    }

    @PostMapping("/employees/{userId}/confirm")
    @PreAuthorize("hasAuthority('employees:EDIT:ALL')")
    public Detail confirm(@PathVariable UUID userId, @Valid @RequestBody ConfirmRequest req, Principal principal) {
        return probationService.confirm(userId, req, principal.getName());
    }
}
