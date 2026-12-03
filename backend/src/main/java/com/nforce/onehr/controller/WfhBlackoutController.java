package com.nforce.onehr.controller;

import com.nforce.onehr.dto.wfh.WfhBlackoutDtos;
import com.nforce.onehr.service.WfhBlackoutService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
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
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.security.Principal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * WFH-06: Work From Home blackout dates. HR manages them; anyone can read the ones that apply to them (so the request
 * form can disable those dates); an approver sees approved requests that now sit on a blackout.
 */
@RestController
@RequestMapping("/api/wfh-blackouts")
@RequiredArgsConstructor
public class WfhBlackoutController {

    private static final String HR = "hasAnyAuthority('attendance_requests:APPROVE:ALL','organization_shifts:CONFIGURE:ALL')";

    private final WfhBlackoutService blackoutService;

    @GetMapping
    @PreAuthorize(HR)
    public List<WfhBlackoutDtos.Blackout> list(Principal principal) {
        return blackoutService.list(principal.getName());
    }

    @PostMapping
    @PreAuthorize(HR)
    public ResponseEntity<WfhBlackoutDtos.Blackout> create(@Valid @RequestBody WfhBlackoutDtos.Save req, Principal principal) {
        return ResponseEntity.status(HttpStatus.CREATED).body(blackoutService.create(req, principal.getName()));
    }

    @PutMapping("/{id}")
    @PreAuthorize(HR)
    public WfhBlackoutDtos.Blackout update(@PathVariable UUID id, @Valid @RequestBody WfhBlackoutDtos.Save req, Principal principal) {
        return blackoutService.update(id, req, principal.getName());
    }

    @DeleteMapping("/{id}")
    @PreAuthorize(HR)
    public ResponseEntity<Void> delete(@PathVariable UUID id, Principal principal) {
        blackoutService.delete(id, principal.getName());
        return ResponseEntity.noContent().build();
    }

    /** The blackouts that apply to the caller, for the request form. */
    @GetMapping("/mine")
    public List<WfhBlackoutDtos.Window> mine(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            Principal principal) {
        return blackoutService.mine(principal.getName(), from, to);
    }

    /** Approved requests that fall on a blackout date: HR sees all, a manager their team. */
    @GetMapping("/flagged")
    @PreAuthorize("hasAuthority('attendance_requests:APPROVE:TEAM')")
    public List<WfhBlackoutDtos.Flagged> flagged(Principal principal) {
        return blackoutService.flagged(principal.getName());
    }
}
