package com.nforce.onehr.controller;

import com.nforce.onehr.dto.payroll.LopReversalDtos.*;
import com.nforce.onehr.entity.LopReversalDocument;
import com.nforce.onehr.service.LopReversalService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * LOP reversal for processed payroll cycles. Reading needs {@code payroll:VIEW:ALL}; initiating, deciding and
 * processing need {@code payroll:CONFIGURE:ALL}. There is deliberately no delete endpoint.
 */
@RestController
@RequestMapping("/api/payroll/lop-reversals")
@RequiredArgsConstructor
public class LopReversalController {

    private static final String VIEW = "hasAuthority('payroll:VIEW:ALL')";
    private static final String MANAGE = "hasAuthority('payroll:CONFIGURE:ALL')";

    private final LopReversalService service;

    @GetMapping("/history")
    @PreAuthorize(VIEW)
    public List<HistoricalLopRecord> history(@RequestParam(required = false) String q,
                                             @RequestParam(required = false) UUID employeeId,
                                             @RequestParam(required = false) @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE) LocalDate month) {
        return service.history(q, employeeId, month);
    }

    @GetMapping("/preview")
    @PreAuthorize(VIEW)
    public PreviewResponse preview(@RequestParam UUID payslipId, @RequestParam(required = false) BigDecimal days) {
        return service.preview(payslipId, days);
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize(MANAGE)
    public ReversalDetail initiate(@Valid @RequestPart("request") InitiateRequest req,
                                   @RequestPart(value = "documents", required = false) List<MultipartFile> documents,
                                   Principal principal) {
        return service.initiate(req, documents, principal.getName());
    }

    /** All requests, filterable by employee, payroll month (any date in it) and status. */
    @GetMapping
    @PreAuthorize(VIEW)
    public List<ReversalSummary> list(@RequestParam(required = false) UUID employeeId,
                                      @RequestParam(required = false) @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE) LocalDate month,
                                      @RequestParam(required = false) String status) {
        return service.list(employeeId, month, status);
    }

    /** Approver queue. */
    @GetMapping("/pending")
    @PreAuthorize(MANAGE)
    public List<ReversalSummary> pending() {
        return service.list(null, null, "PENDING");
    }

    @GetMapping("/{id}")
    @PreAuthorize(VIEW)
    public ReversalDetail get(@PathVariable UUID id) {
        return service.get(id);
    }

    @PostMapping("/{id}/approve")
    @PreAuthorize(MANAGE)
    public ReversalDetail approve(@PathVariable UUID id, @Valid @RequestBody(required = false) DecisionRequest body, Principal principal) {
        return service.approve(id, body == null ? null : body.comments(), principal.getName());
    }

    @PostMapping("/{id}/reject")
    @PreAuthorize(MANAGE)
    public ReversalDetail reject(@PathVariable UUID id, @Valid @RequestBody DecisionRequest body, Principal principal) {
        return service.reject(id, body.comments(), principal.getName());
    }

    @PostMapping("/{id}/process")
    @PreAuthorize(MANAGE)
    public ReversalDetail process(@PathVariable UUID id, @Valid @RequestBody(required = false) DecisionRequest body, Principal principal) {
        return service.process(id, body == null ? null : body.comments(), principal.getName());
    }

    @GetMapping("/{id}/documents/{documentId}")
    @PreAuthorize(VIEW)
    public ResponseEntity<byte[]> document(@PathVariable UUID id, @PathVariable UUID documentId) {
        LopReversalDocument d = service.document(id, documentId);
        MediaType type = d.getContentType() == null ? MediaType.APPLICATION_OCTET_STREAM : MediaType.parseMediaType(d.getContentType());
        return ResponseEntity.ok()
                .contentType(type)
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(d.getFileName(), StandardCharsets.UTF_8).build().toString())
                .body(d.getContent());
    }
}
