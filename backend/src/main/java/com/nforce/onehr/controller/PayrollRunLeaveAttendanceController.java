package com.nforce.onehr.controller;

import com.nforce.onehr.dto.payroll.LeaveAttendanceDtos.*;
import com.nforce.onehr.dto.payroll.LopReversalDtos.HistoricalLopRecord;
import com.nforce.onehr.service.PayrollRunLeaveAttendanceService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** PRK-03 — Leave, Attendance &amp; Payable Units step: Leave Applied, LOP Summary and the run's LOP Reversal view. */
@RestController
@RequestMapping("/api/payroll/runs/{runId}/leave-attendance")
@RequiredArgsConstructor
public class PayrollRunLeaveAttendanceController {

    private final PayrollRunLeaveAttendanceService service;

    @GetMapping("/leave-applied")
    @PreAuthorize("hasAuthority('payroll:VIEW:ALL')")
    public List<LeaveAppliedRow> leaveApplied(@PathVariable UUID runId, @RequestParam(required = false) String leaveType,
            @RequestParam(required = false) String status, @RequestParam(required = false) String q) {
        return service.leaveApplied(runId, leaveType, status, q);
    }

    @PostMapping("/leave-applied/decide")
    @PreAuthorize("hasAuthority('payroll:CONFIGURE:ALL')")
    public DecideLeaveAppliedResponse decide(@PathVariable UUID runId, @Valid @RequestBody DecideLeaveAppliedRequest req, Principal principal) {
        return service.decide(runId, req, principal.getName());
    }

    @GetMapping("/lop-summary")
    @PreAuthorize("hasAuthority('payroll:VIEW:ALL')")
    public List<LopSummaryRow> lopSummary(@PathVariable UUID runId, @RequestParam(required = false) String q) {
        return service.lopSummary(runId, q);
    }

    @GetMapping("/lop-reversal/history")
    @PreAuthorize("hasAuthority('payroll:VIEW:ALL')")
    public List<HistoricalLopRecord> lopReversalHistory(@PathVariable UUID runId, @RequestParam(required = false) String q,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate month) {
        return service.lopReversalHistory(runId, q, month);
    }
}
