package com.nforce.onehr.controller;

import com.nforce.onehr.dto.payroll.*;
import com.nforce.onehr.service.PayrollRunService;
import com.nforce.onehr.service.PayrollRunStepService;
import com.nforce.onehr.service.PayslipService.PayslipFile;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.util.List;
import java.util.UUID;

/** PRK-01 — open / process / lock / unlock a payroll month (OPEN → PROCESSED → LOCKED), plus the run's payslip tools. Super Admin only. */
@RestController
@RequestMapping("/api/payroll/runs")
@RequiredArgsConstructor
public class PayrollRunController {

    private final PayrollRunService payrollRunService;
    private final PayrollRunStepService stepService;

    /** PRK-01 — opens the month in OPEN status; calculates nothing. Idempotent. */
    @PostMapping("/open")
    @PreAuthorize("hasAuthority('payroll:CONFIGURE:ALL')")
    public PayrollRunResponse open(@Valid @RequestBody GenerateDraftRequest req, Principal principal) {
        return payrollRunService.open(req, principal.getName());
    }

    /** PRK-01 — Process Payroll: builds the payslips and moves the run to PROCESSED; can be repeated until it is locked. */
    @PostMapping("/{runId}/process")
    @PreAuthorize("hasAuthority('payroll:CONFIGURE:ALL')")
    public PayrollRunResponse process(@PathVariable UUID runId, Principal principal) {
        return payrollRunService.process(runId, principal.getName());
    }

    @PostMapping("/{runId}/lock")
    @PreAuthorize("hasAuthority('payroll:CONFIGURE:ALL')")
    public PayrollRunResponse lock(@PathVariable UUID runId, Principal principal) {
        return payrollRunService.lock(runId, principal.getName());
    }

    /** PRK-01 — back to PROCESSED; needs a reason and is blocked if a later month is already locked. */
    @PostMapping("/{runId}/unlock")
    @PreAuthorize("hasAuthority('payroll:CONFIGURE:ALL')")
    public PayrollRunResponse unlock(@PathVariable UUID runId, @Valid @RequestBody UnlockRunRequest req, Principal principal) {
        return payrollRunService.unlock(runId, req, principal.getName());
    }

    @GetMapping("/{runId}/unlock-history")
    @PreAuthorize("hasAuthority('payroll:VIEW:ALL')")
    public List<PayrollRunEventResponse> unlockHistory(@PathVariable UUID runId) {
        return payrollRunService.listUnlockHistory(runId);
    }

    @GetMapping("/{runId}/activity")
    @PreAuthorize("hasAuthority('payroll:VIEW:ALL')")
    public List<PayrollRunEventResponse> activity(@PathVariable UUID runId) {
        return payrollRunService.listActivity(runId);
    }

    /** PRK-02 — the six input steps with their completion state. */
    @GetMapping("/{runId}/steps")
    @PreAuthorize("hasAuthority('payroll:VIEW:ALL')")
    public List<PayrollRunStepResponse> steps(@PathVariable UUID runId) {
        return stepService.list(runId);
    }

    @PostMapping("/{runId}/steps/{stepKey}/complete")
    @PreAuthorize("hasAuthority('payroll:CONFIGURE:ALL')")
    public PayrollRunStepResponse completeStep(@PathVariable UUID runId, @PathVariable String stepKey, Principal principal) {
        return stepService.complete(runId, stepKey, principal.getName());
    }

    /** Records a change made inside a step by something that isn't run-scoped on the server (salary revisions, deductions, overrides, claims). */
    @PostMapping("/{runId}/steps/{stepKey}/touch")
    @PreAuthorize("hasAuthority('payroll:CONFIGURE:ALL')")
    public void touchStep(@PathVariable UUID runId, @PathVariable String stepKey, Principal principal) {
        stepService.touchAs(runId, stepKey, principal.getName());
    }

    @GetMapping("/{runId}/summary")
    @PreAuthorize("hasAuthority('payroll:VIEW:ALL')")
    public PayrollRunSummaryResponse summary(@PathVariable UUID runId) {
        return payrollRunService.getSummary(runId);
    }

    // US-C10 — previous-cycle comparison, status counts and the employee variance list, for the
    // reviewer screen shown before Submit/Approve.
    @GetMapping("/{runId}/pre-approval-summary")
    @PreAuthorize("hasAuthority('payroll:VIEW:ALL')")
    public PreApprovalSummaryResponse preApprovalSummary(@PathVariable UUID runId) {
        return payrollRunService.getPreApprovalSummary(runId);
    }

    @GetMapping("/{runId}")
    @PreAuthorize("hasAuthority('payroll:VIEW:ALL')")
    public PayrollRunResponse get(@PathVariable UUID runId) {
        return payrollRunService.get(runId);
    }

    @GetMapping
    @PreAuthorize("hasAuthority('payroll:VIEW:ALL')")
    public List<PayrollRunResponse> list(@RequestParam UUID payGroupId) {
        return payrollRunService.list(payGroupId);
    }

    @GetMapping("/{runId}/payslips")
    @PreAuthorize("hasAuthority('payroll:VIEW:ALL')")
    public List<PayslipResponse> listPayslips(@PathVariable UUID runId) {
        return payrollRunService.listPayslips(runId);
    }

    @GetMapping("/{runId}/payslips/{employeeId}")
    @PreAuthorize("hasAuthority('payroll:VIEW:ALL')")
    public PayslipResponse getPayslip(@PathVariable UUID runId, @PathVariable UUID employeeId) {
        return payrollRunService.getPayslip(runId, employeeId);
    }

    @PostMapping("/{runId}/payslips/{employeeId}/rollback")
    @PreAuthorize("hasAuthority('payroll:CONFIGURE:ALL')")
    public PayslipResponse rollbackEmployeePayslip(@PathVariable UUID runId, @PathVariable UUID employeeId,
            @Valid @RequestBody RollbackEmployeePayslipRequest req, Principal principal) {
        return payrollRunService.rollbackEmployeePayslip(runId, employeeId, req, principal.getName());
    }

    /** Admin "view payslip" — the same rendered PDF the employee would see under My Finances, just
     * reachable from the run console without switching into that employee's own view. Only
     * readable once the run (and therefore the payslip) is LOCKED — see PayslipService. */
    @GetMapping("/{runId}/payslips/{employeeId}/pdf")
    @PreAuthorize("hasAuthority('payroll:VIEW:ALL')")
    public ResponseEntity<byte[]> getPayslipPdf(@PathVariable UUID runId, @PathVariable UUID employeeId, Principal principal) {
        PayslipFile file = payrollRunService.getPayslipPdf(runId, employeeId, principal.getName());
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.inline().filename(file.fileName()).build().toString())
                .contentType(MediaType.APPLICATION_PDF)
                .cacheControl(CacheControl.noStore())
                .body(file.data());
    }

    /** Centralized "Distribute Payslips" — one call for the whole run (or an explicit subset),
     * never a per-employee send button. See PayrollRunService#distributePayslips for what each
     * channel actually does. */
    @PostMapping("/{runId}/payslips/distribute")
    @PreAuthorize("hasAuthority('payroll:CONFIGURE:ALL')")
    public DistributePayslipsResponse distributePayslips(@PathVariable UUID runId,
            @Valid @RequestBody DistributePayslipsRequest req, Principal principal) {
        return payrollRunService.distributePayslips(runId, req, principal.getName());
    }

    /** "Download All" on the Payslips tab — every payslip in the run, zipped. Independent of
     * distribution state; HR can always pull its own copies. */
    @GetMapping("/{runId}/payslips/bulk-pdf")
    @PreAuthorize("hasAuthority('payroll:VIEW:ALL')")
    public ResponseEntity<byte[]> bulkPayslipPdf(@PathVariable UUID runId, Principal principal) {
        PayslipFile file = payrollRunService.bulkPayslipPdf(runId, principal.getName());
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(file.fileName()).build().toString())
                .contentType(MediaType.valueOf("application/zip"))
                .cacheControl(CacheControl.noStore())
                .body(file.data());
    }

    /** "Export to Excel" on the Payslips tab — one Pay Register workbook covering every employee
     * in the run. See PayrollRunService#payRegisterExcel for the column layout. */
    @GetMapping("/{runId}/pay-register")
    @PreAuthorize("hasAuthority('payroll:VIEW:ALL')")
    public ResponseEntity<byte[]> payRegisterExcel(@PathVariable UUID runId) {
        PayslipFile file = payrollRunService.payRegisterExcel(runId);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(file.fileName()).build().toString())
                .contentType(MediaType.parseMediaType(file.contentType()))
                .cacheControl(CacheControl.noStore())
                .body(file.data());
    }

    /** Employees of the run who are not in the bank file, each with the reason. */
    @GetMapping("/{runId}/bank-transfer/left-out")
    @PreAuthorize("hasAuthority('payroll:VIEW:ALL')")
    public ResponseEntity<List<com.nforce.onehr.service.BankTransferExcelService.LeftOutRow>> bankTransferLeftOut(@PathVariable UUID runId) {
        return ResponseEntity.ok(payrollRunService.bankTransferLeftOut(runId));
    }

    /** Bank-details ticket — the bank bulk-upload sheet: bank details + net pay only; everyone left out is on its
     * second sheet with the reason. See PayrollRunService#bankTransferExcel. */
    @GetMapping("/{runId}/bank-transfer")
    @PreAuthorize("hasAuthority('payroll:VIEW:ALL')")
    public ResponseEntity<byte[]> bankTransferExcel(@PathVariable UUID runId) {
        PayslipFile file = payrollRunService.bankTransferExcel(runId);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(file.fileName()).build().toString())
                .contentType(MediaType.parseMediaType(file.contentType()))
                .cacheControl(CacheControl.noStore())
                .body(file.data());
    }
}
