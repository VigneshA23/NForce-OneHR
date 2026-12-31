package com.nforce.onehr.controller;

import com.nforce.onehr.service.AccountOwnerService;
import com.nforce.onehr.service.GovernanceAdminService;
import com.nforce.onehr.service.GovernanceAdminService.*;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Account Owner governance (V346). Every endpoint needs the synthetic ACCOUNT_OWNER authority, which only an
 * active row in account_owners produces (CustomUserDetailsService) — no role, Super Admin included, can supply
 * it. The services re-check ownership, and every command needs {@code confirmHighRisk: true} plus a reason.
 */
@RestController
@RequestMapping("/api/governance")
@RequiredArgsConstructor
@Validated
public class GovernanceController {

    private final AccountOwnerService accountOwnerService;
    private final GovernanceAdminService governanceAdminService;

    public record NominateOwnerRequest(@NotNull UUID userId, @Size(max = 500) String reason, Boolean confirmHighRisk) {}
    public record ReasonRequest(@Size(max = 500) String reason, Boolean confirmHighRisk) {}
    /** {@code name}, {@code description}, {@code areas} and {@code actions} are optional: null keeps the current value. */
    public record UpdateFenceRequest(List<RuleInput> rules, Integer expectedVersion, @Size(max = 500) String reason,
                                     Boolean confirmHighRisk, @Size(max = 100) String name, @Size(max = 500) String description,
                                     List<String> areas, List<String> actions) {}
    public record CreateFenceRequest(@NotNull @Size(max = 100) String name, @Size(max = 500) String description,
                                     List<String> areas, List<String> actions, List<RuleInput> rules,
                                     @Size(max = 500) String reason, Boolean confirmHighRisk) {}
    public record DeleteFenceRequest(Integer expectedVersion, @Size(max = 500) String reason, Boolean confirmHighRisk) {}
    public record GrantRequest(@NotNull UUID userId, @NotNull String module, @NotNull String action, @NotNull String maxScope,
                               @Size(max = 500) String reason, Boolean confirmHighRisk) {}

    // ── Owners ──

    @GetMapping("/owners")
    @PreAuthorize("hasAuthority('ACCOUNT_OWNER')")
    public List<AccountOwnerService.OwnerView> owners(Principal principal) {
        return accountOwnerService.listOwners(principal.getName());
    }

    @PostMapping("/owners")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('ACCOUNT_OWNER')")
    public AccountOwnerService.OwnerView nominate(@RequestBody @jakarta.validation.Valid NominateOwnerRequest req, Principal principal) {
        return accountOwnerService.nominate(req.userId(), req.reason(), req.confirmHighRisk(), principal.getName());
    }

    @PostMapping("/owners/{userId}/remove")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('ACCOUNT_OWNER')")
    public void removeOwner(@PathVariable UUID userId, @RequestBody @jakarta.validation.Valid ReasonRequest req, Principal principal) {
        accountOwnerService.remove(userId, req.reason(), req.confirmHighRisk(), principal.getName());
    }

    // ── Fences ──

    @GetMapping("/fences")
    @PreAuthorize("hasAuthority('ACCOUNT_OWNER')")
    public List<FenceView> fences(Principal principal) {
        return governanceAdminService.listFences(principal.getName());
    }

    @PostMapping("/fences")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('ACCOUNT_OWNER')")
    public FenceView createFence(@RequestBody @jakarta.validation.Valid CreateFenceRequest req, Principal principal) {
        return governanceAdminService.createFence(new FenceDetails(req.name(), req.description(), req.areas(), req.actions()),
                req.rules(), req.reason(), req.confirmHighRisk(), principal.getName());
    }

    @PutMapping("/fences/{code}")
    @PreAuthorize("hasAuthority('ACCOUNT_OWNER')")
    public FenceView updateFence(@PathVariable String code, @RequestBody @jakarta.validation.Valid UpdateFenceRequest req,
                                 Principal principal) {
        FenceDetails details = req.name() == null && req.description() == null && req.areas() == null && req.actions() == null
                ? null : new FenceDetails(req.name(), req.description(), req.areas(), req.actions());
        return governanceAdminService.updateFence(code, details, req.rules(), req.expectedVersion(), req.reason(),
                req.confirmHighRisk(), principal.getName());
    }

    @PostMapping("/fences/{code}/delete")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('ACCOUNT_OWNER')")
    public void deleteFence(@PathVariable String code, @RequestBody @jakarta.validation.Valid DeleteFenceRequest req,
                            Principal principal) {
        governanceAdminService.deleteFence(code, req.expectedVersion(), req.reason(), req.confirmHighRisk(), principal.getName());
    }

    @GetMapping("/areas")
    @PreAuthorize("hasAuthority('ACCOUNT_OWNER')")
    public List<AreaNode> areas(Principal principal) {
        return governanceAdminService.areas(principal.getName());
    }

    // ── Exemptions ──

    @GetMapping("/exemptions")
    @PreAuthorize("hasAuthority('ACCOUNT_OWNER')")
    public List<GrantView> exemptions(Principal principal) {
        return governanceAdminService.listExemptions(principal.getName());
    }

    @PostMapping("/exemptions")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('ACCOUNT_OWNER')")
    public GrantView grantExemption(@RequestBody @jakarta.validation.Valid GrantRequest req, Principal principal) {
        return governanceAdminService.grantExemption(req.userId(), req.module(), req.action(), req.maxScope(), req.reason(),
                req.confirmHighRisk(), principal.getName());
    }

    @PostMapping("/exemptions/{id}/revoke")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('ACCOUNT_OWNER')")
    public void revokeExemption(@PathVariable UUID id, @RequestBody @jakarta.validation.Valid ReasonRequest req, Principal principal) {
        governanceAdminService.revokeExemption(id, req.reason(), principal.getName());
    }

    // ── Delegations ──

    @GetMapping("/delegations")
    @PreAuthorize("hasAuthority('ACCOUNT_OWNER')")
    public List<GrantView> delegations(Principal principal) {
        return governanceAdminService.listDelegations(principal.getName());
    }

    @PostMapping("/delegations")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('ACCOUNT_OWNER')")
    public GrantView grantDelegation(@RequestBody @jakarta.validation.Valid GrantRequest req, Principal principal) {
        return governanceAdminService.grantDelegation(req.userId(), req.module(), req.action(), req.maxScope(), req.reason(),
                req.confirmHighRisk(), principal.getName());
    }

    @PostMapping("/delegations/{id}/revoke")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('ACCOUNT_OWNER')")
    public void revokeDelegation(@PathVariable UUID id, @RequestBody @jakarta.validation.Valid ReasonRequest req, Principal principal) {
        governanceAdminService.revokeDelegation(id, req.reason(), principal.getName());
    }

    // ── History & pickers ──

    @GetMapping("/events")
    @PreAuthorize("hasAuthority('ACCOUNT_OWNER')")
    public Page<EventView> events(@RequestParam(required = false) String type,
                                  @RequestParam(required = false) String outcome,
                                  @RequestParam(required = false) UUID actorId,
                                  @RequestParam(required = false) UUID targetUserId,
                                  @RequestParam(required = false) Instant from,
                                  @RequestParam(required = false) Instant to,
                                  @RequestParam(defaultValue = "0") int page,
                                  @RequestParam(defaultValue = "50") int size,
                                  Principal principal) {
        return governanceAdminService.events(type, outcome, actorId, targetUserId, from, to, page, size, principal.getName());
    }

    @GetMapping("/permissions")
    @PreAuthorize("hasAuthority('ACCOUNT_OWNER')")
    public List<PermissionOption> permissions(Principal principal) {
        return governanceAdminService.permissionOptions(principal.getName());
    }

    @GetMapping("/users")
    @PreAuthorize("hasAuthority('ACCOUNT_OWNER')")
    public List<UserOption> users(Principal principal) {
        return governanceAdminService.userOptions(principal.getName());
    }
}
