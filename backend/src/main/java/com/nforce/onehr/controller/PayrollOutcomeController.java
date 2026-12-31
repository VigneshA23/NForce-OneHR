package com.nforce.onehr.controller;

import com.nforce.onehr.dto.payroll.PayrollOutcomeDtos.*;
import com.nforce.onehr.service.PayrollOutcomeService;
import com.nforce.onehr.service.PayrollRunPayRegisterService;
import com.nforce.onehr.service.PayslipService.PayslipFile;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.util.List;
import java.util.UUID;

/** PRK-06 Pay Register and PRK-07 Payroll Outcome of one run. */
@RestController
@RequestMapping("/api/payroll/runs/{runId}")
@RequiredArgsConstructor
public class PayrollOutcomeController {

    private final PayrollRunPayRegisterService registerService;
    private final PayrollOutcomeService outcomeService;

    // ---- Pay Register (PRK-06)

    @GetMapping("/pay-register-view")
    @PreAuthorize("hasAuthority('payroll:VIEW:ALL')")
    public PayRegister register(@PathVariable UUID runId, @RequestParam(required = false) String workerType, @RequestParam(required = false) String status,
            @RequestParam(required = false) UUID businessUnitId, @RequestParam(required = false) UUID departmentId, @RequestParam(required = false) UUID locationId) {
        return registerService.register(runId, new RegisterFilter(workerType, status, businessUnitId, departmentId, locationId));
    }

    @GetMapping("/pay-register-view/excel")
    @PreAuthorize("hasAuthority('payroll:VIEW:ALL')")
    public ResponseEntity<byte[]> registerExcel(@PathVariable UUID runId, @RequestParam(required = false) String workerType, @RequestParam(required = false) String status,
            @RequestParam(required = false) UUID businessUnitId, @RequestParam(required = false) UUID departmentId, @RequestParam(required = false) UUID locationId) {
        return file(registerService.excel(runId, new RegisterFilter(workerType, status, businessUnitId, departmentId, locationId)));
    }

    @GetMapping("/pay-register-view/{employeeId}/calculation")
    @PreAuthorize("hasAuthority('payroll:VIEW:ALL')")
    public Calculation calculation(@PathVariable UUID runId, @PathVariable UUID employeeId) {
        return registerService.calculation(runId, employeeId);
    }

    // ---- Payroll Outcome (PRK-07)

    @GetMapping("/outcome")
    @PreAuthorize("hasAuthority('payroll:VIEW:ALL')")
    public Outcome outcome(@PathVariable UUID runId) {
        return outcomeService.outcome(runId);
    }

    @GetMapping("/outcome/payslips")
    @PreAuthorize("hasAuthority('payroll:VIEW:ALL')")
    public PayslipList payslips(@PathVariable UUID runId, @RequestParam(required = false) String workerType, @RequestParam(required = false) String jobTitle,
            @RequestParam(required = false) UUID businessUnitId, @RequestParam(required = false) UUID departmentId, @RequestParam(required = false) UUID locationId,
            @RequestParam(required = false) String q) {
        return outcomeService.payslipList(runId, new EmployeeFilter(workerType, jobTitle, businessUnitId, departmentId, locationId, q));
    }

    @PostMapping("/outcome/payslips/release")
    @PreAuthorize("hasAuthority('payroll:CONFIGURE:ALL')")
    public ActionResult release(@PathVariable UUID runId, @Valid @RequestBody EmployeeSelection req, Principal principal) {
        return outcomeService.release(runId, req.getEmployeeIds(), principal.getName());
    }

    @PostMapping("/outcome/payslips/hold-back")
    @PreAuthorize("hasAuthority('payroll:CONFIGURE:ALL')")
    public ActionResult holdBack(@PathVariable UUID runId, @Valid @RequestBody EmployeeSelection req, Principal principal) {
        return outcomeService.holdBack(runId, req.getEmployeeIds(), principal.getName());
    }

    @PostMapping("/outcome/payslips/send-email")
    @PreAuthorize("hasAuthority('payroll:CONFIGURE:ALL')")
    public ActionResult sendEmail(@PathVariable UUID runId, @Valid @RequestBody EmployeeSelection req, Principal principal) {
        return outcomeService.sendPayslipEmails(runId, req.getEmployeeIds(), principal.getName());
    }

    @PostMapping("/outcome/payslips/download")
    @PreAuthorize("hasAuthority('payroll:VIEW:ALL')")
    public ResponseEntity<byte[]> download(@PathVariable UUID runId, @Valid @RequestBody EmployeeSelection req, Principal principal) {
        return file(outcomeService.downloadPayslips(runId, req.getEmployeeIds(), principal.getName()));
    }

    @GetMapping("/outcome/bulk-downloads")
    @PreAuthorize("hasAuthority('payroll:VIEW:ALL')")
    public List<BulkDownloadRow> bulkDownloads(@PathVariable UUID runId) {
        return outcomeService.bulkDownloads(runId);
    }

    @GetMapping("/outcome/bulk-downloads/{downloadId}")
    @PreAuthorize("hasAuthority('payroll:VIEW:ALL')")
    public ResponseEntity<byte[]> redownload(@PathVariable UUID runId, @PathVariable UUID downloadId, Principal principal) {
        return file(outcomeService.redownload(runId, downloadId, principal.getName()));
    }

    @GetMapping("/outcome/fnf")
    @PreAuthorize("hasAuthority('payroll:VIEW:ALL')")
    public List<FnfRow> fnf(@PathVariable UUID runId) {
        return outcomeService.fnfStatements(runId);
    }

    @PostMapping("/outcome/fnf/send-email")
    @PreAuthorize("hasAuthority('payroll:CONFIGURE:ALL')")
    public ActionResult sendFnf(@PathVariable UUID runId, @Valid @RequestBody CaseSelection req) {
        return outcomeService.sendFnfStatements(runId, req.getCaseIds());
    }

    @GetMapping("/outcome/payments")
    @PreAuthorize("hasAuthority('payroll:VIEW:ALL')")
    public Payments payments(@PathVariable UUID runId) {
        return outcomeService.payments(runId);
    }

    @PostMapping("/outcome/payments/mode")
    @PreAuthorize("hasAuthority('payroll:CONFIGURE:ALL')")
    public ActionResult setMode(@PathVariable UUID runId, @Valid @RequestBody PaymentModeRequest req, Principal principal) {
        return outcomeService.setPaymentMode(runId, req.getEmployeeIds(), req.getMode(), principal.getName());
    }

    @PostMapping("/outcome/payments/mark-paid")
    @PreAuthorize("hasAuthority('payroll:CONFIGURE:ALL')")
    public ActionResult markPaid(@PathVariable UUID runId, @Valid @RequestBody EmployeeSelection req, Principal principal) {
        return outcomeService.markPaid(runId, req.getEmployeeIds(), principal.getName());
    }

    private static ResponseEntity<byte[]> file(PayslipFile f) {
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(f.fileName()).build().toString())
                .contentType(MediaType.parseMediaType(f.contentType()))
                .cacheControl(CacheControl.noStore())
                .body(f.data());
    }
}
