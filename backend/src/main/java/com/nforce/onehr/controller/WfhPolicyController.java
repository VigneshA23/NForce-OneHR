package com.nforce.onehr.controller;

import com.nforce.onehr.dto.attendance.WfhPolicyDto;
import com.nforce.onehr.service.WfhPolicyService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.security.Principal;
import java.util.List;
import java.util.UUID;

/**
 * WFH-01 / WFH-02: HR keeps several Work From Home policies (limits, notice, durations, approval,
 * restricted days, over-limit behaviour), one of them the org default. Gated like the other
 * attendance rules in Organization Masters.
 */
@RestController
@RequestMapping("/api/wfh-policies")
@RequiredArgsConstructor
public class WfhPolicyController {

    private final WfhPolicyService wfhPolicyService;

    @GetMapping
    @PreAuthorize("hasAuthority('organization_shifts:CONFIGURE:ALL')")
    public List<WfhPolicyDto> list() {
        return wfhPolicyService.list();
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('organization_shifts:CONFIGURE:ALL')")
    public WfhPolicyDto get(@PathVariable UUID id) {
        return wfhPolicyService.get(id);
    }

    @PostMapping
    @PreAuthorize("hasAuthority('organization_shifts:CONFIGURE:ALL')")
    public ResponseEntity<WfhPolicyDto> create(@Valid @RequestBody WfhPolicyDto dto, Principal principal) {
        return ResponseEntity.status(HttpStatus.CREATED).body(wfhPolicyService.create(dto, principal.getName()));
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('organization_shifts:CONFIGURE:ALL')")
    public WfhPolicyDto update(@PathVariable UUID id, @Valid @RequestBody WfhPolicyDto dto, Principal principal) {
        return wfhPolicyService.update(id, dto, principal.getName());
    }

    @PostMapping("/{id}/default")
    @PreAuthorize("hasAuthority('organization_shifts:CONFIGURE:ALL')")
    public WfhPolicyDto makeDefault(@PathVariable UUID id, Principal principal) {
        return wfhPolicyService.makeDefault(id, principal.getName());
    }

    @DeleteMapping("/{id}")
    @PreAuthorize("hasAuthority('organization_shifts:CONFIGURE:ALL')")
    public ResponseEntity<Void> delete(@PathVariable UUID id, Principal principal) {
        wfhPolicyService.delete(id, principal.getName());
        return ResponseEntity.noContent().build();
    }
}
