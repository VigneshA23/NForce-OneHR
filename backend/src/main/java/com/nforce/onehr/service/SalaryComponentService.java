package com.nforce.onehr.service;

import com.nforce.onehr.dto.payroll.CreateSalaryComponentCatalogRequest;
import com.nforce.onehr.dto.payroll.SalaryComponentCatalogResponse;
import com.nforce.onehr.dto.payroll.UpdateSalaryComponentCatalogRequest;
import com.nforce.onehr.entity.SalaryComponent;
import com.nforce.onehr.entity.SalaryComponentType;
import com.nforce.onehr.entity.User;
import com.nforce.onehr.repository.SalaryComponentRepository;
import com.nforce.onehr.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * US-C20 — the shared Salary Component catalog's own admin CRUD (create/edit/deactivate), same
 * split as {@link LeaveTypeService} from {@link LeaveService}'s read side. {@link
 * SalaryStructureService} is the consumer — it reads this catalog but never writes to it.
 *
 * <p>No delete here, deliberately — US-C20's own rule is "a component used by a structure or a
 * processed payroll cannot be deleted, only deactivated," and since nothing in this codebase
 * distinguishes "never used" from "used," the simplest correct implementation is to never offer
 * delete at all, only {@code active}, toggled through {@link #update}.
 */
@Service
@RequiredArgsConstructor
public class SalaryComponentService {

    private final SalaryComponentRepository salaryComponentRepository;
    private final UserRepository userRepository;
    private final AuditService auditService;
    private final AuditSnapshotSerializer auditSnapshot;

    @Transactional
    public SalaryComponentCatalogResponse create(CreateSalaryComponentCatalogRequest req, String actorEmail) {
        String name = req.getName().trim();
        if (salaryComponentRepository.existsByNameIgnoreCase(name)) {
            throw new IllegalArgumentException("A salary component named '" + name + "' already exists");
        }

        SalaryComponent component = SalaryComponent.builder()
                .name(name)
                .type(req.getType())
                .taxable(req.isTaxable())
                .exemptNewRegime(req.isExemptNewRegime())
                .paidOutsideAnnual(req.isPaidOutsideAnnual())
                .includeInTax(req.isIncludeInTax())
                .taxSection(req.getTaxSection() != null ? req.getTaxSection().trim() : null)
                .includedInCtc(req.isIncludedInCtc())
                .shownOnPayslip(req.isShownOnPayslip())
                .prorateOnLop(req.isProrateOnLop())
                .build();
        normalizeTaxTreatment(component, true);
        component = salaryComponentRepository.save(component);

        User actor = requireActor(actorEmail);
        String after = auditSnapshot.toJson(snapshot(component));
        auditService.log(actor.getId(), "SALARY_COMPONENT_CREATED", component.getId(), null, after);

        return toResponse(component);
    }

    @Transactional
    public SalaryComponentCatalogResponse update(UUID id, UpdateSalaryComponentCatalogRequest req, String actorEmail) {
        SalaryComponent component = salaryComponentRepository.findById(id)
                .orElseThrow(() -> new NoSuchElementException("Salary component not found: " + id));

        String before = auditSnapshot.toJson(snapshot(component));

        if (req.getName() != null && !req.getName().isBlank()) {
            String newName = req.getName().trim();
            salaryComponentRepository.findByNameIgnoreCase(newName)
                    .filter(existing -> !existing.getId().equals(id))
                    .ifPresent(existing -> {
                        throw new IllegalArgumentException("A salary component named '" + newName + "' already exists");
                    });
            component.setName(newName);
        }
        if (req.getType() != null) component.setType(req.getType());
        if (req.getTaxable() != null) {
            component.setTaxable(req.getTaxable());
            // Making a component taxable again drops the new-regime exemption unless the caller says otherwise.
            if (req.getTaxable() && req.getExemptNewRegime() == null) component.setExemptNewRegime(false);
        }
        if (req.getExemptNewRegime() != null) component.setExemptNewRegime(req.getExemptNewRegime());
        if (req.getPaidOutsideAnnual() != null) component.setPaidOutsideAnnual(req.getPaidOutsideAnnual());
        if (req.getIncludeInTax() != null) component.setIncludeInTax(req.getIncludeInTax());
        if (req.getTaxSection() != null) component.setTaxSection(req.getTaxSection().trim());
        if (req.getIncludedInCtc() != null) component.setIncludedInCtc(req.getIncludedInCtc());
        if (req.getShownOnPayslip() != null) component.setShownOnPayslip(req.getShownOnPayslip());
        if (req.getProrateOnLop() != null) component.setProrateOnLop(req.getProrateOnLop());
        if (req.getActive() != null) component.setActive(req.getActive());
        if (req.getAccountingCode() != null) component.setAccountingCode(req.getAccountingCode().trim());
        normalizeTaxTreatment(component, false);
        component = salaryComponentRepository.save(component);

        User actor = requireActor(actorEmail);
        String after = auditSnapshot.toJson(snapshot(component));
        auditService.log(actor.getId(), "SALARY_COMPONENT_UPDATED", component.getId(), before, after);

        return toResponse(component);
    }

    @Transactional(readOnly = true)
    public List<SalaryComponentCatalogResponse> list() {
        return salaryComponentRepository.findAllByOrderByDisplayOrderAscNameAsc().stream()
                .map(this::toResponse)
                .collect(Collectors.toList());
    }

    // Keka's "Order of components" screen (§3.8) — assigns displayOrder = position in the given
    // list, one transaction, one audit entry covering the whole reorder rather than one per row
    // (same "batch write, single log entry" convention as the rest of this module's bulk ops).
    // An id in the catalog but left out of orderedIds keeps its current position unchanged rather
    // than being pushed to the end — the UI always sends the full list, so this only matters for
    // a row created by someone else between this screen loading and the save.
    @Transactional
    public List<SalaryComponentCatalogResponse> reorder(List<UUID> orderedIds, String actorEmail) {
        List<SalaryComponent> components = salaryComponentRepository.findAllById(orderedIds);
        Map<UUID, SalaryComponent> byId = components.stream()
                .collect(Collectors.toMap(SalaryComponent::getId, c -> c));

        List<SalaryComponent> toSave = new ArrayList<>();
        for (int i = 0; i < orderedIds.size(); i++) {
            SalaryComponent component = byId.get(orderedIds.get(i));
            if (component == null) continue; // id no longer exists — skip rather than fail the whole reorder
            if (component.getDisplayOrder() != i) {
                component.setDisplayOrder(i);
                toSave.add(component);
            }
        }
        salaryComponentRepository.saveAll(toSave);

        User actor = requireActor(actorEmail);
        auditService.log(actor.getId(), "SALARY_COMPONENTS_REORDERED", null, null,
                auditSnapshot.toJson(Map.of("reorderedCount", toSave.size())));

        return list();
    }

    private static final java.util.Set<String> NEW_REGIME_EXEMPT_TYPES = java.util.Set.of(
            SalaryComponentType.EARNING, SalaryComponentType.REIMBURSEMENT, SalaryComponentType.DEDUCTION);
    private static final java.util.Set<String> OUTSIDE_ANNUAL_TYPES = java.util.Set.of(
            SalaryComponentType.EARNING, SalaryComponentType.REIMBURSEMENT, SalaryComponentType.AD_HOC_EARNING);

    /**
     * TX-01 / TX-02: keeps the tax-treatment flags consistent. The new-regime exemption needs a tax-exempt component of type
     * Allowance, Reimbursement or Deduction; "paid outside the annual salary" is fixed on for ad-hoc earnings and only allowed for
     * earnings and reimbursements; the include-in-tax setting only means something for a component paid outside the annual salary.
     */
    static void normalizeTaxTreatment(SalaryComponent c, boolean creating) {
        if (c.isExemptNewRegime()) {
            if (!NEW_REGIME_EXEMPT_TYPES.contains(c.getType())) {
                throw new IllegalArgumentException("Exemption under the new tax regime is only available for Allowance, Reimbursement and Deduction components");
            }
            if (c.isTaxable()) {
                throw new IllegalArgumentException("A component can be exempted under the new tax regime only if it is tax exempted (non-taxable)");
            }
        }
        if (SalaryComponentType.AD_HOC_EARNING.equals(c.getType())) {
            c.setPaidOutsideAnnual(true);
        } else if (c.isPaidOutsideAnnual() && !OUTSIDE_ANNUAL_TYPES.contains(c.getType())) {
            throw new IllegalArgumentException("Only earning and reimbursement components can be paid outside the annual salary");
        }
        if (!c.isPaidOutsideAnnual()) c.setIncludeInTax(true);
    }

    private User requireActor(String email) {
        return userRepository.findByEmail(email)
                .orElseThrow(() -> new IllegalStateException("Actor not found"));
    }

    private Map<String, Object> snapshot(SalaryComponent c) {
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("name", c.getName());
        snapshot.put("type", c.getType());
        snapshot.put("taxable", c.isTaxable());
        snapshot.put("exemptNewRegime", c.isExemptNewRegime());
        snapshot.put("paidOutsideAnnual", c.isPaidOutsideAnnual());
        snapshot.put("includeInTax", c.isIncludeInTax());
        snapshot.put("taxSection", c.getTaxSection());
        snapshot.put("includedInCtc", c.isIncludedInCtc());
        snapshot.put("shownOnPayslip", c.isShownOnPayslip());
        snapshot.put("prorateOnLop", c.isProrateOnLop());
        snapshot.put("active", c.isActive());
        snapshot.put("accountingCode", c.getAccountingCode());
        return snapshot;
    }

    private SalaryComponentCatalogResponse toResponse(SalaryComponent c) {
        return SalaryComponentCatalogResponse.builder()
                .id(c.getId())
                .name(c.getName())
                .type(c.getType())
                .taxable(c.isTaxable())
                .exemptNewRegime(c.isExemptNewRegime())
                .paidOutsideAnnual(c.isPaidOutsideAnnual())
                .includeInTax(c.isIncludeInTax())
                .taxSection(c.getTaxSection())
                .includedInCtc(c.isIncludedInCtc())
                .shownOnPayslip(c.isShownOnPayslip())
                .prorateOnLop(c.isProrateOnLop())
                .active(c.isActive())
                .displayOrder(c.getDisplayOrder())
                .accountingCode(c.getAccountingCode())
                .build();
    }
}
