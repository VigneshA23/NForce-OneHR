package com.nforce.onehr.dto.payroll;

import lombok.Builder;
import lombok.Data;

import java.util.UUID;

@Data
@Builder
public class SalaryComponentCatalogResponse {
    private UUID id;
    private String name;
    private String type;
    private boolean taxable;
    private boolean exemptNewRegime;
    private boolean paidOutsideAnnual;
    private boolean includeInTax;
    private String taxSection;
    private boolean includedInCtc;
    private boolean shownOnPayslip;
    private boolean prorateOnLop;
    private boolean active;
    private int displayOrder;
    private String accountingCode;
}
