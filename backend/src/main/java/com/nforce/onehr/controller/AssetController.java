package com.nforce.onehr.controller;

import com.nforce.onehr.dto.asset.*;
import com.nforce.onehr.service.AssetBulkImportService;
import com.nforce.onehr.service.AssetService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.security.Principal;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/assets")
@RequiredArgsConstructor
public class AssetController {

    private final AssetService assetService;
    private final AssetBulkImportService bulkImportService;

    // ── Reference data ────────────────────────────────────

    @GetMapping("/categories")
    public List<AssetCategoryResponse> listCategories() {
        return assetService.listCategories();
    }

    // ── Employee: own assignments ─────────────────────────

    @GetMapping("/my-assignments")
    public List<AssetAssignmentResponse> myAssignments(Principal principal) {
        return assetService.myAssignments(principal.getName());
    }

    @PostMapping("/assignments/{id}/acknowledge")
    public AssetAssignmentResponse acknowledge(@PathVariable Long id, Principal principal) {
        return assetService.acknowledgeReceipt(id, principal.getName());
    }

    // ── Asset requests ────────────────────────────────────

    @PostMapping("/requests")
    @ResponseStatus(HttpStatus.CREATED)
    public AssetRequestResponse submitRequest(@Valid @RequestBody SubmitAssetRequestRequest req,
                                              Principal principal) {
        return assetService.submitRequest(req, principal.getName());
    }

    @GetMapping("/requests/mine")
    public List<AssetRequestResponse> myRequests(Principal principal) {
        return assetService.myRequests(principal.getName());
    }

    @PostMapping("/requests/{id}/withdraw")
    public AssetRequestResponse withdrawRequest(@PathVariable Long id, Principal principal) {
        return assetService.withdrawRequest(id, principal.getName());
    }

    // ── Approval Center: pending requests ─────────────────
    // Decisions are made HERE — not on any other page.

    @GetMapping("/requests/pending")
    @PreAuthorize("hasAuthority('assets:APPROVE:TEAM')")
    public List<AssetRequestResponse> pendingForApprover(Principal principal) {
        return assetService.listPendingForApprover(principal.getName());
    }

    @PostMapping("/requests/{id}/approve")
    public AssetRequestResponse approveRequest(@PathVariable Long id, Principal principal) {
        return assetService.approveRequest(id, principal.getName());
    }

    @PostMapping("/requests/{id}/reject")
    public AssetRequestResponse rejectRequest(@PathVariable Long id,
                                               @RequestBody DecisionRequest req,
                                               Principal principal) {
        return assetService.rejectRequest(id, req.getReason(), principal.getName());
    }

    // ── HR Admin: inventory management ───────────────────

    @GetMapping
    public List<AssetResponse> listAllAssets(Principal principal) {
        return assetService.listAllAssets(principal.getName());
    }

    // Lightweight count for callers (e.g. the admin dashboard's asset count tile) that don't
    // need per-asset category/location/assignee details — avoids paying for listAllAssets's
    // full hydration just to read a count.
    @GetMapping("/count")
    public Map<String, Long> countAssets(Principal principal) {
        return Map.of("count", assetService.countAssets(principal.getName()));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public AssetResponse createAsset(@Valid @RequestBody CreateAssetRequest req, Principal principal) {
        return assetService.createAsset(req, principal.getName());
    }

    // ── HR Admin: Bulk Add (gated by assets:CREATE:ALL in the service) ──

    @GetMapping("/bulk/template")
    public ResponseEntity<byte[]> bulkTemplate(Principal principal) {
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"asset-bulk-upload-template.xlsx\"")
                .contentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .body(bulkImportService.template(principal.getName()));
    }

    @PostMapping(value = "/bulk/validate", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public AssetBulkValidationResponse bulkValidate(@RequestParam MultipartFile file, Principal principal) {
        return bulkImportService.validate(file, principal.getName());
    }

    @PostMapping(value = "/bulk/import", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> bulkImport(@RequestParam MultipartFile file, Principal principal) {
        return bulkImportService.importAssets(file, principal.getName());
    }

    @PutMapping("/{id}")
    public AssetResponse updateAsset(@PathVariable Long id, @Valid @RequestBody CreateAssetRequest req, Principal principal) {
        return assetService.updateAsset(id, req, principal.getName());
    }

    @PostMapping("/{id}/complete-repair")
    public AssetResponse completeRepair(@PathVariable Long id, @RequestBody Map<String, String> req, Principal principal) {
        return assetService.completeRepair(id, req.get("condition"), principal.getName());
    }

    @PostMapping("/{id}/assign")
    public AssetResponse assignAsset(@PathVariable Long id,
                                     @Valid @RequestBody AssignAssetRequest req,
                                     Principal principal) {
        return assetService.assignAsset(id, req, principal.getName());
    }

    @PostMapping("/{id}/reassign")
    public AssetResponse reassignAsset(@PathVariable Long id,
                                       @Valid @RequestBody AssignAssetRequest req,
                                       Principal principal) {
        return assetService.reassignAsset(id, req, principal.getName());
    }

    @PostMapping("/{id}/mark-returned")
    public AssetResponse markReturned(@PathVariable Long id,
                                      @Valid @RequestBody MarkReturnedRequest req,
                                      Principal principal) {
        return assetService.markReturned(id, req, principal.getName());
    }

    @PostMapping("/{id}/retire")
    public AssetResponse retireAsset(@PathVariable Long id, Principal principal) {
        return assetService.retireAsset(id, principal.getName());
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteAsset(@PathVariable Long id, Principal principal) {
        assetService.deleteAsset(id, principal.getName());
    }

    @GetMapping("/available-by-category/{categoryId}")
    public List<AssetResponse> availableByCategory(@PathVariable Integer categoryId, Principal principal) {
        return assetService.availableByCategory(categoryId, principal.getName());
    }

    // ── HR Admin: fulfill approved requests ──────────────

    @PostMapping("/requests/{id}/fulfill")
    public AssetRequestResponse fulfillRequest(@PathVariable Long id,
                                               @Valid @RequestBody FulfillAssetRequestRequest req,
                                               Principal principal) {
        return assetService.fulfillRequest(id, req, principal.getName());
    }

    // ── Manager: team view ────────────────────────────────

    @GetMapping("/team-assignments")
    @PreAuthorize("hasAuthority('assets:APPROVE:TEAM')")
    public List<AssetAssignmentResponse> teamAssignments(Principal principal) {
        return assetService.teamAssignments(principal.getName());
    }

    @GetMapping("/requests/team")
    @PreAuthorize("hasAuthority('assets:APPROVE:TEAM')")
    public List<AssetRequestResponse> teamRequests(Principal principal) {
        return assetService.teamRequests(principal.getName());
    }

    // ── Tile summaries ────────────────────────────────────

    @GetMapping("/tiles/employee")
    public Map<String, Object> employeeTiles(Principal principal) {
        return assetService.employeeTileSummary(principal.getName());
    }

    @GetMapping("/tiles/manager")
    @PreAuthorize("hasAuthority('assets:APPROVE:TEAM')")
    public Map<String, Object> managerTiles(Principal principal) {
        return assetService.managerTileSummary(principal.getName());
    }

    @GetMapping("/tiles/hr")
    public Map<String, Object> hrTiles(Principal principal) {
        return assetService.hrTileSummary(principal.getName());
    }
}
