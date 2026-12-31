package com.nforce.onehr.controller;

import com.nforce.onehr.dto.attendance.ApproveRegularizationRequest;
import com.nforce.onehr.dto.attendance.AttendanceRequestResponse;
import com.nforce.onehr.dto.attendance.CreateAttendanceRequest;
import com.nforce.onehr.dto.attendance.RejectRegularizationRequest;
import com.nforce.onehr.service.AttendanceRequestService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** Work From Home / Partial Day requests. See AttendanceRequestService for the flow's semantics. */
@RestController
@RequestMapping("/api/attendance/requests")
@RequiredArgsConstructor
public class AttendanceRequestController {

    private final AttendanceRequestService attendanceRequestService;

    @PostMapping
    public ResponseEntity<AttendanceRequestResponse> submit(
            @Valid @RequestBody CreateAttendanceRequest req, Principal principal) {
        AttendanceRequestResponse created = attendanceRequestService.submit(req, principal.getName());
        return ResponseEntity.status(HttpStatus.CREATED).body(created);
    }

    @GetMapping("/mine")
    public List<AttendanceRequestResponse> mine(Principal principal) {
        return attendanceRequestService.listMine(principal.getName());
    }

    /** "View Available Balance" — hours already committed this month vs. the 2h/month cap. */
    @GetMapping("/partial-day-balance")
    public AttendanceRequestService.PartialDayBalance partialDayBalance(
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date, Principal principal) {
        return attendanceRequestService.getPartialDayBalance(principal.getName(), date);
    }

    /** WFH's "Remaining balance" line — days used this month vs. the enforced 2-day/month cap. */
    @GetMapping("/wfh-balance")
    public AttendanceRequestService.WfhBalance wfhBalance(
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date, Principal principal) {
        return attendanceRequestService.getWfhBalance(principal.getName(), date);
    }

    /** WFH-03: what a date range would do (working days, skipped dates, any rule it would break), without saving it. */
    @PostMapping("/wfh-range/preview")
    public com.nforce.onehr.dto.attendance.WfhRangeDtos.Preview previewWfhRange(
            @Valid @RequestBody com.nforce.onehr.dto.attendance.WfhRangeDtos.RangeRequest req, Principal principal) {
        return attendanceRequestService.previewWfhRange(req, principal.getName());
    }

    /** WFH-03: one Work From Home request for a date range: one row per working day, saved together. */
    @PostMapping("/wfh-range")
    public ResponseEntity<com.nforce.onehr.dto.attendance.WfhRangeDtos.Result> submitWfhRange(
            @Valid @RequestBody com.nforce.onehr.dto.attendance.WfhRangeDtos.RangeRequest req, Principal principal) {
        return ResponseEntity.status(HttpStatus.CREATED).body(attendanceRequestService.submitWfhRange(req, principal.getName()));
    }

    /** WFH-03: approve all, some or none of a range's days; the days not listed are rejected. */
    @PostMapping("/wfh-range/{groupId}/decide")
    @PreAuthorize("hasAuthority('attendance_requests:APPROVE:TEAM')")
    public com.nforce.onehr.dto.attendance.WfhRangeDtos.DecisionResult decideWfhRange(
            @PathVariable UUID groupId,
            @Valid @RequestBody com.nforce.onehr.dto.attendance.WfhRangeDtos.Decision decision, Principal principal) {
        return attendanceRequestService.decideWfhRange(groupId, decision, principal.getName());
    }

    /** WFH-01: the caller's effective Work From Home policy plus their usage around the date. */
    @GetMapping("/wfh-policy")
    public com.nforce.onehr.dto.attendance.WfhPolicyForEmployeeResponse wfhPolicy(
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date, Principal principal) {
        return attendanceRequestService.getWfhPolicyForEmployee(principal.getName(), date);
    }

    /** Approved WFH requests in [from, to] for the caller's direct reports — My Team. */
    @GetMapping("/team/wfh")
    @PreAuthorize("hasAuthority('attendance_requests:VIEW:TEAM')")
    public List<AttendanceRequestResponse> teamApprovedWfh(
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            Principal principal) {
        return attendanceRequestService.listTeamApprovedWfh(principal.getName(), from, to);
    }

    /** Approved WFH requests in [from, to] for the caller's peers — My Team: Peers view. */
    @GetMapping("/peers/wfh")
    public List<AttendanceRequestResponse> peerApprovedWfh(
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            Principal principal) {
        return attendanceRequestService.listPeerApprovedWfh(principal.getName(), from, to);
    }

    @GetMapping("/pending")
    @PreAuthorize("hasAuthority('attendance_requests:APPROVE:TEAM')")
    public List<AttendanceRequestResponse> pending(Principal principal) {
        return attendanceRequestService.listPendingForApprover(principal.getName());
    }

    /** WFH-04: withdraw (pending) or cancel (approved). Who may do it, and when, is decided in the service. */
    @PostMapping("/{id}/cancel")
    public AttendanceRequestResponse cancel(@PathVariable UUID id,
                                            @RequestBody(required = false) CancelBody body,
                                            Principal principal) {
        return attendanceRequestService.cancel(id, body == null ? null : body.reason(), principal.getName());
    }

    public record CancelBody(String reason) {}

    /** WFH-04: withdrawn and cancelled requests for the Approval Center (and, for HR, the approved ones that can be cancelled). */
    @GetMapping("/cancel-activity")
    @PreAuthorize("hasAuthority('attendance_requests:APPROVE:TEAM')")
    public AttendanceRequestService.WfhCancelActivity cancelActivity(Principal principal) {
        return attendanceRequestService.cancelActivity(principal.getName());
    }

    @PatchMapping("/{id}/approve")
    @PreAuthorize("hasAuthority('attendance_requests:APPROVE:TEAM')")
    public AttendanceRequestResponse approve(@PathVariable UUID id,
                                              @RequestBody(required = false) ApproveRegularizationRequest req,
                                              Principal principal) {
        String comment = req != null ? req.getComment() : null;
        return attendanceRequestService.approve(id, comment, principal.getName());
    }

    @PatchMapping("/{id}/reject")
    @PreAuthorize("hasAuthority('attendance_requests:APPROVE:TEAM')")
    public AttendanceRequestResponse reject(@PathVariable UUID id,
                                             @Valid @RequestBody RejectRegularizationRequest req,
                                             Principal principal) {
        return attendanceRequestService.reject(id, req.getComment(), principal.getName());
    }
}
