package com.nforce.onehr.controller;

import com.nforce.onehr.dto.LeaveLedgerDtos.AdjustmentRequest;
import com.nforce.onehr.dto.LeaveLedgerDtos.LedgerView;
import com.nforce.onehr.dto.LeaveLedgerDtos.Mismatch;
import com.nforce.onehr.dto.LeaveLedgerDtos.UploadResult;
import com.nforce.onehr.dto.LeaveLedgerDtos.UploadRow;
import com.nforce.onehr.dto.LeaveLedgerDtos.UploadValidation;
import com.nforce.onehr.service.LeaveLedgerService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.util.List;
import java.util.UUID;

/** LV-11: the leave ledger — the employee's own, HR's view of anyone's, manual adjustments and reconciliation. */
@RestController
@RequiredArgsConstructor
public class LeaveLedgerController {

    private final LeaveLedgerService ledgerService;

    /** The caller's own ledger for a leave year (default: current). */
    @GetMapping("/api/leave/ledger")
    public LedgerView myLedger(@RequestParam(required = false) Integer year, Principal principal) {
        return ledgerService.myLedger(principal.getName(), year);
    }

    @GetMapping("/api/leave-config/employees/{userId}/ledger")
    @PreAuthorize("hasAuthority('leave_configuration:VIEW:ALL')")
    public LedgerView employeeLedger(@PathVariable UUID userId, @RequestParam(required = false) Integer year) {
        return ledgerService.ledgerFor(userId, year);
    }

    /** A manual credit (positive days) or debit (negative) with a reason. */
    @PostMapping("/api/leave-config/adjustments")
    @PreAuthorize("hasAuthority('leave:ADJUST:ALL')")
    public LedgerView adjust(@Valid @RequestBody AdjustmentRequest req, Principal principal) {
        return ledgerService.adjust(req, principal.getName());
    }

    /** Row-by-row check of a bulk adjustment file (read in the browser); nothing is saved. */
    @PostMapping("/api/leave-config/adjustments/upload/validate")
    @PreAuthorize("hasAuthority('leave:ADJUST:ALL')")
    public UploadValidation validateUpload(@RequestBody List<UploadRow> rows) {
        return ledgerService.validate(rows);
    }

    /** Applies a clean bulk adjustment file, all rows or none. */
    @PostMapping("/api/leave-config/adjustments/upload/apply")
    @PreAuthorize("hasAuthority('leave:ADJUST:ALL')")
    public UploadResult applyUpload(@RequestBody List<UploadRow> rows, Principal principal) {
        return ledgerService.applyUpload(rows, principal.getName());
    }

    /** Balances whose ledger doesn't add up to them, for a leave year (default: current); empty = all reconcile. */
    @GetMapping("/api/leave-config/ledger/reconciliation")
    @PreAuthorize("hasAuthority('leave_configuration:VIEW:ALL')")
    public List<Mismatch> reconciliation(@RequestParam(required = false) Integer year) {
        return ledgerService.reconcile(year);
    }
}
