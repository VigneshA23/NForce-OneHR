package com.nforce.onehr.controller;

import com.nforce.onehr.dto.revert.RevertDtos.*;
import com.nforce.onehr.service.revert.RevertKind;
import com.nforce.onehr.service.revert.RevertService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * HR Revert/Undo. Every route needs {@code <module>:REVERT:ALL} (fenced: Super Admins only with an Account
 * Owner's say-so); the history list needs audit-security view or any REVERT permission. All validation,
 * conflict detection and authorization is repeated in {@link RevertService}.
 */
@RestController
@RequestMapping("/api/reverts")
@RequiredArgsConstructor
public class RevertController {

    private final RevertService revertService;

    @GetMapping("/{module}/operations")
    @PreAuthorize("@revertAccess.allows(authentication, #module)")
    public List<OperationView> operations(@PathVariable String module, @RequestParam String targetType,
                                          @RequestParam(required = false) String targetId,
                                          @RequestParam(required = false) List<String> targetIds, Principal principal) {
        if (targetIds != null && !targetIds.isEmpty())
            return revertService.operations(module, targetType, targetIds, principal.getName());
        if (targetId == null || targetId.isBlank()) throw new IllegalArgumentException("targetId or targetIds is required");
        return revertService.operations(module, targetType, targetId, principal.getName());
    }

    @GetMapping("/{module}/recent")
    @PreAuthorize("@revertAccess.allows(authentication, #module)")
    public List<OperationView> recent(@PathVariable String module, @RequestParam(defaultValue = "30") int days, Principal principal) {
        return revertService.recent(module, days, principal.getName());
    }

    @GetMapping("/{module}/operations/{operationId}/preview")
    @PreAuthorize("@revertAccess.allows(authentication, #module)")
    public PreviewView preview(@PathVariable String module, @PathVariable UUID operationId,
                               @RequestParam(defaultValue = "REVERT") RevertKind kind, Principal principal) {
        return revertService.preview(module, operationId, kind, principal.getName());
    }

    @PostMapping("/{module}/operations/{operationId}/revert")
    @PreAuthorize("@revertAccess.allows(authentication, #module)")
    public ResultView revert(@PathVariable String module, @PathVariable UUID operationId,
                             @Valid @RequestBody RevertRequest req, Principal principal) {
        return revertService.revert(module, operationId, req.reason(), req.stateHash(), principal.getName());
    }

    @PostMapping("/{module}/operations/{operationId}/redo")
    @PreAuthorize("@revertAccess.allows(authentication, #module)")
    public ResultView redo(@PathVariable String module, @PathVariable UUID operationId,
                           @Valid @RequestBody RevertRequest req, Principal principal) {
        return revertService.redo(module, operationId, req.reason(), req.stateHash(), principal.getName());
    }

    @GetMapping("/{module}/operations/{operationId}/history")
    @PreAuthorize("@revertAccess.allows(authentication, #module)")
    public HistoryView history(@PathVariable String module, @PathVariable UUID operationId, Principal principal) {
        return revertService.history(module, operationId, principal.getName());
    }

    @GetMapping
    @PreAuthorize("@revertAccess.canViewHistory(authentication)")
    public Page<TransactionView> search(@RequestParam(required = false) String module,
                                        @RequestParam(required = false) UUID actorId,
                                        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
                                        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
                                        @RequestParam(defaultValue = "0") int page,
                                        @RequestParam(defaultValue = "25") int size) {
        return revertService.search(module, actorId, from, to, page, size);
    }
}
