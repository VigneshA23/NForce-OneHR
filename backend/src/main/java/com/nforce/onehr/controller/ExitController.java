package com.nforce.onehr.controller;

import com.nforce.onehr.dto.exit.ExitDtos.*;
import com.nforce.onehr.service.ExitService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.util.List;
import java.util.UUID;

/**
 * Exit management. Three audiences with three scopes:
 * <ul>
 *   <li>{@code /me/**} - the caller's own exit only (identity from the token);</li>
 *   <li>{@code /team/**} - the caller's direct and indirect reportees (checked in the service per case);</li>
 *   <li>{@code /org/**} - every case, gated by {@code exit_management:*:ALL} (HR Admin, Super Admin).</li>
 * </ul>
 * A case id that is not the caller's own / not in their reporting line is a 403 from the service.
 */
@RestController
@RequestMapping("/api/exit")
@RequiredArgsConstructor
public class ExitController {

    private static final String VIEW = "hasAuthority('exit_management:VIEW:ALL')";
    private static final String APPROVE = "hasAuthority('exit_management:APPROVE:ALL')";
    private static final String CONFIGURE = "hasAuthority('exit_management:CONFIGURE:ALL')";

    private final ExitService exitService;

    // ---- every signed-in user
    @GetMapping("/access")
    public ExitAccess access(Principal principal) {
        return exitService.access(principal.getName());
    }

    @GetMapping("/me")
    public MyExit mine(Principal principal) {
        return exitService.mine(principal.getName());
    }

    @GetMapping("/me/preview")
    public ResignPreview preview(Principal principal) {
        return exitService.preview(principal.getName());
    }

    @PostMapping(value = "/me/resign", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ExitCaseDetail resign(@Valid @RequestPart("request") ResignRequest req,
                                 @RequestPart(value = "letter", required = false) MultipartFile letter,
                                 Principal principal) {
        return exitService.resign(req, letter, principal.getName());
    }

    @PostMapping("/me/withdraw")
    public ExitCaseDetail withdraw(@Valid @RequestBody WithdrawRequest req, Principal principal) {
        return exitService.withdraw(req, principal.getName());
    }

    @GetMapping("/cases/{id}/letter")
    public ResponseEntity<byte[]> letter(@PathVariable UUID id, Principal principal) {
        ExitService.Letter l = exitService.letter(id, principal.getName());
        MediaType type;
        try {
            type = MediaType.parseMediaType(l.contentType());
        } catch (Exception e) {
            type = MediaType.APPLICATION_OCTET_STREAM;
        }
        return ResponseEntity.ok()
                .contentType(type)
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename(l.name(), StandardCharsets.UTF_8).build().toString())
                .body(l.content());
    }

    // ---- reporting line
    @GetMapping("/team")
    public List<ExitCaseDto> team(Principal principal) {
        return exitService.team(principal.getName());
    }

    @GetMapping("/team/{id}")
    public ExitCaseDetail teamCase(@PathVariable UUID id, Principal principal) {
        return exitService.teamCase(id, principal.getName());
    }

    @PostMapping("/team/{id}/decision")
    public ExitCaseDetail decide(@PathVariable UUID id, @Valid @RequestBody ManagerDecisionRequest req, Principal principal) {
        return exitService.managerDecide(id, req, principal.getName());
    }

    @PostMapping("/team/{id}/withdrawal")
    public ExitCaseDetail decideWithdrawal(@PathVariable UUID id, @Valid @RequestBody WithdrawalDecisionRequest req, Principal principal) {
        return exitService.managerWithdrawalDecision(id, req, principal.getName());
    }

    // ---- HR / Super Admin
    @GetMapping("/org/dashboard")
    @PreAuthorize(VIEW)
    public Dashboard dashboard() {
        return exitService.dashboard();
    }

    @GetMapping("/org/cases")
    @PreAuthorize(VIEW)
    public List<ExitCaseDto> orgCases(@RequestParam(required = false) String status,
                                      @RequestParam(required = false) String q, Principal principal) {
        return exitService.orgCases(status, q, principal.getName());
    }

    @GetMapping("/org/cases/{id}")
    @PreAuthorize(VIEW)
    public ExitCaseDetail orgCase(@PathVariable UUID id, Principal principal) {
        return exitService.orgCase(id, principal.getName());
    }

    @PostMapping("/org/cases/{id}/approve")
    @PreAuthorize(APPROVE)
    public ExitCaseDetail approve(@PathVariable UUID id, @Valid @RequestBody HrApproveRequest req, Principal principal) {
        return exitService.hrApprove(id, req, principal.getName());
    }

    @PostMapping("/org/cases/{id}/reject")
    @PreAuthorize(APPROVE)
    public ExitCaseDetail reject(@PathVariable UUID id, @Valid @RequestBody CommentRequest req, Principal principal) {
        return exitService.hrReject(id, req, principal.getName());
    }

    @PostMapping("/org/cases/{id}/withdrawal")
    @PreAuthorize(APPROVE)
    public ExitCaseDetail withdrawal(@PathVariable UUID id, @Valid @RequestBody WithdrawalDecisionRequest req, Principal principal) {
        return exitService.hrWithdrawalDecision(id, req, principal.getName());
    }

    @PostMapping("/org/initiate")
    @PreAuthorize(APPROVE)
    public ExitCaseDetail initiate(@Valid @RequestBody InitiateRequest req, Principal principal) {
        return exitService.initiate(req, principal.getName());
    }

    @GetMapping("/org/settings")
    @PreAuthorize(VIEW)
    public SettingsDto settings() {
        return exitService.settings();
    }

    @PutMapping("/org/settings")
    @PreAuthorize(CONFIGURE)
    public SettingsDto updateSettings(@Valid @RequestBody UpdateSettingsRequest req, Principal principal) {
        return exitService.updateSettings(req, principal.getName());
    }
}
