package com.nforce.onehr.controller;

import com.nforce.onehr.dto.wfh.WfhAnchorDtos;
import com.nforce.onehr.service.WfhAnchorService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.security.Principal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * WFH-05: office (anchor) days per team, department or location, and the weekly hybrid roster. HR may set any
 * scope; a manager only their own team (checked in the service).
 */
@RestController
@RequestMapping("/api/wfh-anchor")
@RequiredArgsConstructor
public class WfhAnchorController {

    private final WfhAnchorService anchorService;

    /** The caller's own anchor days, for the WFH request form. */
    @GetMapping("/mine")
    public WfhAnchorDtos.Mine mine(Principal principal) {
        return anchorService.mine(principal.getName());
    }

    @GetMapping("/rules")
    @PreAuthorize("hasAuthority('attendance_requests:APPROVE:TEAM')")
    public List<WfhAnchorDtos.Rule> rules(Principal principal) {
        return anchorService.list(principal.getName());
    }

    @GetMapping("/scopes")
    @PreAuthorize("hasAuthority('attendance_requests:APPROVE:TEAM')")
    public WfhAnchorDtos.Scopes scopes(Principal principal) {
        return anchorService.scopes(principal.getName());
    }

    @PutMapping("/rules")
    @PreAuthorize("hasAuthority('attendance_requests:APPROVE:TEAM')")
    public WfhAnchorDtos.Rule save(@Valid @RequestBody WfhAnchorDtos.SaveRule req, Principal principal) {
        return anchorService.save(req, principal.getName());
    }

    @DeleteMapping("/rules/{id}")
    @PreAuthorize("hasAuthority('attendance_requests:APPROVE:TEAM')")
    public ResponseEntity<Void> delete(@PathVariable UUID id, Principal principal) {
        anchorService.delete(id, principal.getName());
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/roster")
    @PreAuthorize("hasAuthority('attendance_requests:APPROVE:TEAM')")
    public WfhAnchorDtos.Roster roster(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate weekStart,
            @RequestParam(required = false) String scopeType,
            @RequestParam(required = false) UUID scopeId,
            Principal principal) {
        return anchorService.roster(weekStart, scopeType, scopeId, principal.getName());
    }
}
