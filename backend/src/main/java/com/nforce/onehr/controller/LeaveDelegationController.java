package com.nforce.onehr.controller;

import com.nforce.onehr.dto.ApprovalDelegationDtos.CreateDelegationRequest;
import com.nforce.onehr.dto.ApprovalDelegationDtos.DelegationDto;
import com.nforce.onehr.dto.ApprovalDelegationDtos.MyDelegations;
import com.nforce.onehr.service.ApprovalDelegationService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.util.UUID;

/**
 * LV-12: an approver hands their leave approvals to someone else for a date range (e.g. while on leave). Only
 * people who approve leave themselves (leave:APPROVE:TEAM) have approvals to hand over.
 */
@RestController
@RequestMapping("/api/leave/delegations")
@RequiredArgsConstructor
public class LeaveDelegationController {

    private final ApprovalDelegationService delegationService;

    /** Current and upcoming delegations the caller gave and received, and who they may delegate to. */
    @GetMapping
    @PreAuthorize("hasAuthority('leave:APPROVE:TEAM')")
    public MyDelegations mine(Principal principal) {
        return delegationService.mine(principal.getName());
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('leave:APPROVE:TEAM')")
    public DelegationDto create(@Valid @RequestBody CreateDelegationRequest req, Principal principal) {
        return delegationService.create(req, principal.getName());
    }

    @PostMapping("/{id}/revoke")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('leave:APPROVE:TEAM')")
    public void revoke(@PathVariable UUID id, Principal principal) {
        delegationService.revoke(id, principal.getName());
    }
}
