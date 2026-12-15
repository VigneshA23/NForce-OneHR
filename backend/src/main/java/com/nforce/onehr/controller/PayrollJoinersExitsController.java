package com.nforce.onehr.controller;

import com.nforce.onehr.dto.payroll.PayrollJoinersExitsResponse;
import com.nforce.onehr.dto.payroll.SetPayActionRequest;
import com.nforce.onehr.service.PayrollJoinersExitsService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.util.UUID;

/** PRK-04 — "New Joinees &amp; Exits" step: joiners, leavers (with their pay action) and Full &amp; Final settlements. */
@RestController
@RequestMapping("/api/payroll/runs/{runId}/joiners-exits")
@RequiredArgsConstructor
public class PayrollJoinersExitsController {

    private final PayrollJoinersExitsService payrollJoinersExitsService;

    @GetMapping
    @PreAuthorize("hasAuthority('payroll:VIEW:ALL')")
    public PayrollJoinersExitsResponse get(@PathVariable UUID runId) {
        return payrollJoinersExitsService.build(runId);
    }

    /** Applies at the next Process Payroll. */
    @PutMapping("/pay-action")
    @PreAuthorize("hasAuthority('payroll:CONFIGURE:ALL')")
    public ResponseEntity<Void> setPayAction(@PathVariable UUID runId, @Valid @RequestBody SetPayActionRequest req, Principal principal) {
        payrollJoinersExitsService.setPayAction(runId, req, principal.getName());
        return ResponseEntity.noContent().build();
    }
}
