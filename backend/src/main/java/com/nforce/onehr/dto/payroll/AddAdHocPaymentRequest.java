package com.nforce.onehr.dto.payroll;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.util.UUID;

@Getter
@Setter
public class AddAdHocPaymentRequest {

    @NotNull
    private UUID employeeId;

    // Must resolve to an active, AD_HOC_EARNING-type SalaryComponent catalog entry — see
    // AdHocPaymentService#add.
    @NotBlank
    private String componentName;

    @NotNull
    @DecimalMin(value = "0", inclusive = false, message = "amount must be greater than zero")
    private BigDecimal amount;

    @NotBlank
    private String reason;

    /** ADHOC (default) or BONUS. */
    @jakarta.validation.constraints.Pattern(regexp = "ADHOC|BONUS", message = "kind must be ADHOC or BONUS")
    private String kind;
}
