package com.nforce.onehr.controller;

import com.nforce.onehr.dto.ApprovalItemDto;
import com.nforce.onehr.dto.revert.RevertDtos.OperationView;
import com.nforce.onehr.service.ApprovalCenterService;
import com.nforce.onehr.service.revert.RevertService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.util.List;

/**
 * Unified Approval Center queue.
 *
 * HARD RULE: This is the ONLY endpoint family that issues approval/rejection
 * decisions. No other controller/endpoint may approve or reject any request type.
 * The individual service-level approve/reject endpoints (leave, expenses, assets,
 * regularization) do the actual work; this controller aggregates the pending
 * queue into a single unified view and delegates decisions to the appropriate
 * service.
 */
@RestController
@RequestMapping("/api/approvals")
@RequiredArgsConstructor
public class ApprovalCenterController {

    private final ApprovalCenterService approvalCenterService;
    private final RevertService revertService;

    /** All pending approval items visible to the caller - see {@link ApprovalCenterService#pendingApprovals}. */
    @GetMapping
    public List<ApprovalItemDto> pendingApprovals(Principal principal) {
        return approvalCenterService.pendingApprovals(principal.getName());
    }

    /**
     * Recent Approval Center decisions HR may revert (HR Revert): those recalled to Pending (approvals:REVERT:ALL), plus
     * approved regularizations (attendance:REVERT:ALL) and expense-claim decisions (expenses:REVERT:ALL), each listed only
     * to holders of its own permission. Recalling sends the request back through its approval workflow; it never decides
     * it. The revert itself is POST /api/reverts/{module}/...
     */
    @GetMapping("/decided")
    @PreAuthorize("hasAnyAuthority('approvals:REVERT:ALL', 'attendance:REVERT:ALL', 'expenses:REVERT:ALL')")
    public List<OperationView> decided(@RequestParam(defaultValue = "30") int days, Principal principal) {
        return revertService.decided(days, principal.getName());
    }
}
