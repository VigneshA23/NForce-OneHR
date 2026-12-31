package com.nforce.onehr.controller;

import com.nforce.onehr.dto.payroll.StatutoryStepDtos.*;
import com.nforce.onehr.service.PayrollRunStatutoryOverrideService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.util.UUID;

/** PRK-05 — the Statutory override step of a run. {@code ruleType} is PROFESSIONAL_TAX, ESI, PF, TDS or LWF. */
@RestController
@RequestMapping("/api/payroll/runs/{runId}/statutory-overrides/{ruleType}")
@RequiredArgsConstructor
public class PayrollRunStatutoryOverrideController {

    private final PayrollRunStatutoryOverrideService service;

    @GetMapping
    @PreAuthorize("hasAuthority('payroll:VIEW:ALL')")
    public OverridePage list(@PathVariable UUID runId, @PathVariable String ruleType, @RequestParam(required = false) String q,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "10") int size) {
        return service.list(runId, ruleType, q, page, size);
    }

    @GetMapping("/preview")
    @PreAuthorize("hasAuthority('payroll:VIEW:ALL')")
    public Preview preview(@PathVariable UUID runId, @PathVariable String ruleType, @RequestParam UUID employeeId) {
        return service.preview(runId, ruleType, employeeId);
    }

    /** Creates or updates the employee's override for this run's cycle. Applies at the next Process Payroll. */
    @PutMapping
    @PreAuthorize("hasAuthority('payroll:CONFIGURE:ALL')")
    public OverrideRow save(@PathVariable UUID runId, @PathVariable String ruleType, @Valid @RequestBody SaveOverrideRequest req, Principal principal) {
        return service.save(runId, ruleType, req, principal.getName());
    }

    @DeleteMapping
    @PreAuthorize("hasAuthority('payroll:CONFIGURE:ALL')")
    public ResponseEntity<Void> clear(@PathVariable UUID runId, @PathVariable String ruleType, @RequestParam UUID employeeId, Principal principal) {
        service.clear(runId, ruleType, employeeId, principal.getName());
        return ResponseEntity.noContent().build();
    }
}
