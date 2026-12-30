package com.nforce.onehr.controller;

import com.nforce.onehr.dto.opportunity.OpportunityDtos.AssignOpportunityRequest;
import com.nforce.onehr.dto.opportunity.OpportunityDtos.CandidateResponse;
import com.nforce.onehr.dto.opportunity.OpportunityDtos.InterestResponse;
import com.nforce.onehr.dto.opportunity.OpportunityDtos.OpportunityRequest;
import com.nforce.onehr.dto.opportunity.OpportunityDtos.OpportunityResponse;
import com.nforce.onehr.service.OpportunityService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.util.List;
import java.util.UUID;

/** US-A10/A11/A12: internal opportunities for benched employees. Permission/visibility rules live in the service. */
@RestController
@RequestMapping("/api/opportunities")
@RequiredArgsConstructor
public class OpportunityController {

    private final OpportunityService service;

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('opportunities:CREATE:ALL')")
    public OpportunityResponse post(@Valid @RequestBody OpportunityRequest req, Principal principal) {
        return service.post(principal.getName(), req);
    }

    @GetMapping
    public List<OpportunityResponse> list(Principal principal) {
        return service.list(principal.getName());
    }

    @PostMapping("/{id}/interest")
    @ResponseStatus(HttpStatus.CREATED)
    public void expressInterest(@PathVariable UUID id, Principal principal) {
        service.expressInterest(principal.getName(), id);
    }

    @GetMapping("/{id}/interests")
    @PreAuthorize("hasAuthority('opportunities:VIEW:ALL')")
    public List<InterestResponse> interests(@PathVariable UUID id, Principal principal) {
        return service.interests(principal.getName(), id);
    }

    @GetMapping("/{id}/candidates")
    @PreAuthorize("hasAuthority('opportunities:APPROVE:ALL')")
    public List<CandidateResponse> candidates(@PathVariable UUID id, Principal principal) {
        return service.candidates(principal.getName(), id);
    }

    /** US-A12: assign an employee — creates the allocation, ends their bench, closes the opportunity once it is full. */
    @PostMapping("/{id}/assign")
    @PreAuthorize("hasAuthority('opportunities:APPROVE:ALL')")
    public OpportunityResponse assign(@PathVariable UUID id, @Valid @RequestBody AssignOpportunityRequest req,
                                       Principal principal) {
        return service.assign(principal.getName(), id, req);
    }

    /** Close an opportunity that is no longer needed; who may close which one is decided in the service. */
    @PostMapping("/{id}/close")
    @PreAuthorize("hasAnyAuthority('opportunities:APPROVE:ALL', 'opportunities:CREATE:ALL')")
    public OpportunityResponse close(@PathVariable UUID id, Principal principal) {
        return service.close(principal.getName(), id);
    }
}
