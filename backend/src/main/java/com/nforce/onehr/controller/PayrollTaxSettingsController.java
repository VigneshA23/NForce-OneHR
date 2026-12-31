package com.nforce.onehr.controller;

import com.nforce.onehr.service.TaxSettingsService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** TX-03 - the tax settings payroll screens need to read (the full settings live under /api/admin/finances). */
@RestController
@RequestMapping("/api/payroll/tax-settings")
@RequiredArgsConstructor
public class PayrollTaxSettingsController {

    public record PayrollView(boolean professionalTaxEnabled) {}

    private final TaxSettingsService taxSettings;

    @GetMapping
    @PreAuthorize("hasAuthority('payroll:VIEW:ALL')")
    public PayrollView view() {
        return new PayrollView(taxSettings.professionalTaxEnabled());
    }
}
