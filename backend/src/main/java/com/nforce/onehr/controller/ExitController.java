package com.nforce.onehr.controller;

import com.nforce.onehr.service.OnboardingService;
import com.nforce.onehr.dto.onboarding.OnboardingItemDto;
import com.nforce.onehr.dto.exit.ExitDtos.*;
import com.nforce.onehr.service.ExitAccessService;
import com.nforce.onehr.service.ExitClearanceService;
import com.nforce.onehr.service.ExitDocumentService;
import com.nforce.onehr.service.ExitFnfService;
import com.nforce.onehr.service.ExitReportService;
import com.nforce.onehr.service.ExitInterviewService;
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
import java.time.LocalDate;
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
    private final ExitClearanceService clearanceService;
    private final ExitInterviewService interviewService;
    private final ExitFnfService fnfService;
    private final ExitDocumentService documentService;
    private final ExitAccessService accessService;
    private final ExitReportService reportService;
    private final OnboardingService onboardingService;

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

    @PostMapping(value = "/org/initiate", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize(APPROVE)
    public ExitCaseDetail initiate(@Valid @RequestPart("request") InitiateRequest req,
                                   @RequestPart(value = "letter", required = false) MultipartFile letter, Principal principal) {
        return exitService.initiate(req, letter, principal.getName());
    }

    @GetMapping("/org/retirement-date")
    @PreAuthorize(VIEW)
    public RetirementDate retirementDate(@RequestParam UUID employeeUserId) {
        return exitService.retirementDate(employeeUserId);
    }

    @GetMapping("/org/cases/{id}/onboarding-pending")
    @PreAuthorize(APPROVE)
    public List<OnboardingItemDto> onboardingPending(@PathVariable UUID id) {
        return onboardingService.pendingForExit(id);
    }

    @PostMapping("/org/cases/{id}/onboarding-not-applicable")
    @PreAuthorize(APPROVE)
    public List<OnboardingItemDto> onboardingNotApplicable(@PathVariable UUID id, @RequestBody List<UUID> itemIds, Principal principal) {
        return onboardingService.markNotApplicable(id, itemIds, principal.getName());
    }

    @PostMapping("/org/cases/{id}/release-fnf")
    @PreAuthorize(APPROVE)
    public ExitCaseDetail releaseFnf(@PathVariable UUID id, @Valid @RequestBody FnfReleaseRequest req, Principal principal) {
        return exitService.releaseFnf(id, req, principal.getName());
    }

    @GetMapping("/org/cases/{id}/notice")
    @PreAuthorize(VIEW)
    public NoticeSettlementDto notice(@PathVariable UUID id, @RequestParam(required = false) LocalDate lwd,
                                      @RequestParam(required = false) String decision, @RequestParam(required = false) Boolean adjustLeave) {
        return exitService.noticePreview(id, lwd, decision, adjustLeave);
    }

    @PutMapping("/org/cases/{id}/shortfall")
    @PreAuthorize(APPROVE)
    public ExitCaseDetail shortfall(@PathVariable UUID id, @Valid @RequestBody ShortfallRequest req, Principal principal) {
        return exitService.updateShortfall(id, req, principal.getName());
    }


    // ---- US-E08 / US-E09: clearance and asset return. Ownership of each task is enforced in the service (403).
    @GetMapping("/clearance/mine")
    public List<MyClearanceTask> myClearance(Principal principal) {
        return clearanceService.mine(principal.getName());
    }

    @PutMapping("/clearance/tasks/{taskId}")
    public ClearanceTaskDto updateClearance(@PathVariable UUID taskId, @Valid @RequestBody ClearanceUpdateRequest req, Principal principal) {
        return clearanceService.update(taskId, req, principal.getName());
    }

    @GetMapping("/cases/{caseId}/assets")
    public List<AssetReturnDto> assets(@PathVariable UUID caseId, Principal principal) {
        return clearanceService.assets(caseId, principal.getName());
    }

    @PutMapping("/assets/{returnId}")
    public AssetReturnDto markAsset(@PathVariable UUID returnId, @Valid @RequestBody AssetReturnRequest req, Principal principal) {
        return clearanceService.markAsset(returnId, req, principal.getName());
    }

    @GetMapping("/org/clearance/template")
    @PreAuthorize(VIEW)
    public List<ClearanceTemplateItem> clearanceTemplate() {
        return clearanceService.template();
    }

    @PutMapping("/org/clearance/template")
    @PreAuthorize(CONFIGURE)
    public List<ClearanceTemplateItem> saveClearanceTemplate(@RequestBody List<@Valid ClearanceTemplateItem> items, Principal principal) {
        return clearanceService.saveTemplate(items, principal.getName());
    }

    @GetMapping("/org/clearance/owners")
    @PreAuthorize(VIEW)
    public List<ClearanceOwnerDto> clearanceOwners() {
        return clearanceService.owners();
    }

    @PutMapping("/org/clearance/owners")
    @PreAuthorize(CONFIGURE)
    public List<ClearanceOwnerDto> saveClearanceOwners(@RequestBody List<@Valid ClearanceOwnerInput> items, Principal principal) {
        return clearanceService.saveOwners(items, principal.getName());
    }

    // ---- US-E10: exit interview. The employee fills it in; answers are readable by HR only (exit_management), never by managers.
    @GetMapping("/me/interview")
    public InterviewState myInterview(Principal principal) {
        return interviewService.state(principal.getName());
    }

    @PostMapping("/me/interview")
    public InterviewState submitInterview(@Valid @RequestBody SubmitInterviewRequest req, Principal principal) {
        return interviewService.submit(req, principal.getName());
    }

    @GetMapping("/org/cases/{id}/interview")
    @PreAuthorize(VIEW)
    public InterviewResponseDto caseInterview(@PathVariable UUID id) {
        return interviewService.forCase(id);
    }

    @GetMapping("/org/interview/summary")
    @PreAuthorize(VIEW)
    public InterviewSummary interviewSummary() {
        return interviewService.summary();
    }

    @GetMapping("/org/interview/questions")
    @PreAuthorize(VIEW)
    public List<QuestionDto> interviewQuestions() {
        return interviewService.questions();
    }

    @PutMapping("/org/interview/questions")
    @PreAuthorize(CONFIGURE)
    public List<QuestionDto> saveInterviewQuestions(@RequestBody List<@Valid QuestionInput> items, Principal principal) {
        return interviewService.saveQuestions(items, principal.getName());
    }

    // ---- US-E11: Full & Final settlement
    @GetMapping("/org/cases/{id}/fnf")
    @PreAuthorize(VIEW)
    public FnfSheetDto fnf(@PathVariable UUID id) {
        return fnfService.sheet(id);
    }

    @PostMapping("/org/cases/{id}/fnf/calculate")
    @PreAuthorize(APPROVE)
    public FnfSheetDto calculateFnf(@PathVariable UUID id, Principal principal) {
        return fnfService.calculate(id, principal.getName());
    }

    @PostMapping("/org/cases/{id}/fnf/lines")
    @PreAuthorize(APPROVE)
    public FnfSheetDto addFnfLine(@PathVariable UUID id, @Valid @RequestBody ManualLineRequest req, Principal principal) {
        return fnfService.addLine(id, req, principal.getName());
    }

    @DeleteMapping("/org/cases/{id}/fnf/lines/{lineId}")
    @PreAuthorize(APPROVE)
    public FnfSheetDto removeFnfLine(@PathVariable UUID id, @PathVariable UUID lineId, Principal principal) {
        return fnfService.removeLine(id, lineId, principal.getName());
    }

    @PostMapping("/org/cases/{id}/fnf/finalize")
    @PreAuthorize(APPROVE)
    public FnfSheetDto finalizeFnf(@PathVariable UUID id, Principal principal) {
        FnfSheetDto sheet = fnfService.finalizeSheet(id, principal.getName());
        documentService.refreshFnfStatement(id, principal.getName());
        return sheet;
    }

    @PostMapping("/org/cases/{id}/fnf/reopen")
    @PreAuthorize(APPROVE)
    public FnfSheetDto reopenFnf(@PathVariable UUID id, @Valid @RequestBody ReopenRequest req, Principal principal) {
        FnfSheetDto sheet = fnfService.reopen(id, req.reason(), principal.getName());
        documentService.refreshFnfStatement(id, principal.getName());
        return sheet;
    }

    // ---- US-E12: exit documents. Downloads are checked in the service (own documents, or exit_management).
    @GetMapping("/org/cases/{id}/documents")
    @PreAuthorize(VIEW)
    public DocumentsState documents(@PathVariable UUID id) {
        return documentService.state(id);
    }

    @PostMapping("/org/cases/{id}/documents")
    @PreAuthorize(APPROVE)
    public DocumentsState generateDocuments(@PathVariable UUID id, @Valid @RequestBody GenerateLettersRequest req, Principal principal) {
        return documentService.generate(id, req, principal.getName());
    }

    @GetMapping("/me/documents")
    public List<ExitDocumentDto> myDocuments(Principal principal) {
        return documentService.mine(principal.getName());
    }

    @GetMapping("/documents/{documentId}/download")
    public ResponseEntity<byte[]> downloadDocument(@PathVariable UUID documentId, Principal principal) {
        ExitDocumentService.File f = documentService.download(documentId, principal.getName());
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_PDF)
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(f.name(), StandardCharsets.UTF_8).build().toString())
                .body(f.content());
    }

    // ---- US-E13: reportees HR must reassign before the last working day
    @GetMapping("/org/cases/{id}/reportees")
    @PreAuthorize(VIEW)
    public List<ReporteeDto> reportees(@PathVariable UUID id) {
        return accessService.reportees(id);
    }

    // ---- US-E16: dashboard table, Excel export and attrition analytics
    @GetMapping("/org/report")
    @PreAuthorize(VIEW)
    public ExitReport report(@RequestParam(required = false) String department, @RequestParam(required = false) String location,
                             @RequestParam(required = false) String exitType, @RequestParam(required = false) String status,
                             @RequestParam(required = false) LocalDate from, @RequestParam(required = false) LocalDate to,
                             @RequestParam(required = false) String tile) {
        return reportService.report(new ExitReportService.Filter(department, location, exitType, status, from, to, tile));
    }

    @GetMapping("/org/report/export")
    @PreAuthorize(VIEW)
    public ResponseEntity<byte[]> exportReport(@RequestParam(required = false) String department, @RequestParam(required = false) String location,
                                               @RequestParam(required = false) String exitType, @RequestParam(required = false) String status,
                                               @RequestParam(required = false) LocalDate from, @RequestParam(required = false) LocalDate to,
                                               @RequestParam(required = false) String tile) {
        byte[] xlsx = reportService.export(new ExitReportService.Filter(department, location, exitType, status, from, to, tile));
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename("exits.xlsx").build().toString())
                .body(xlsx);
    }

    @GetMapping("/org/analytics")
    @PreAuthorize(VIEW)
    public ExitAnalytics analytics(@RequestParam(required = false) Integer year) {
        return reportService.analytics(year != null ? year : LocalDate.now().getYear());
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
