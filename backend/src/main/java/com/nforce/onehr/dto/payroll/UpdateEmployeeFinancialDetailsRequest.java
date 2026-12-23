package com.nforce.onehr.dto.payroll;

import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.time.LocalDate;

/** Null on any field means "leave unchanged" — same convention as ProfileService#update and
 * UpdateSalaryComponentCatalogRequest. {@code pfEnabled}/{@code esiEnabled} are booleans, so they
 * can't use that null-means-unchanged convention — they're always applied when the request is
 * submitted (the edit form always knows and sends their current/intended value). */
@Data
public class UpdateEmployeeFinancialDetailsRequest {

    @Size(max = 50)
    @Pattern(regexp = "^$|^[0-9]{9,18}$", message = "Account number must be 9 to 18 digits")
    private String bankAccountNumber;

    @Size(max = 150)
    @Pattern(regexp = "^$|^[A-Za-z]+(?:[ '.&-][A-Za-z]+)*$", message = "Bank name must contain letters and spaces only")
    private String bankName;

    @Size(max = 20)
    private String bankIfsc;

    @Size(max = 150)
    @Pattern(regexp = "^$|^[A-Za-z]+(?:[ '.&-][A-Za-z]+)*$", message = "Name on account must contain letters and spaces only")
    private String accountHolderName;

    @Size(max = 20)
    @Pattern(regexp = "^$|^[A-Z]{5}[0-9]{4}[A-Z]$", message = "PAN must be in the format ABCDE1234F")
    private String panNumber;

    @Size(max = 20)
    @Pattern(regexp = "^$|^[0-9]{12}$", message = "UAN must be exactly 12 digits")
    private String uanNumber;

    @Size(max = 20)
    @Pattern(regexp = "^$|^[0-9]{10,17}$", message = "ESI number must be 10 to 17 digits")
    private String esiNumber;

    private boolean pfEnabled;

    @Size(max = 30)
    @Pattern(regexp = "^$|^[A-Za-z0-9/-]{5,30}$", message = "PF number must be 5 to 30 letters, digits, / or -")
    private String pfNumber;

    private LocalDate pfRegistrationDate;

    @Size(max = 150)
    @Pattern(regexp = "^$|^[A-Za-z]+(?:[ '.&-][A-Za-z]+)*$", message = "Name as per PF must contain letters and spaces only")
    private String nameAsPerPf;

    private boolean esiEnabled;

    @Size(max = 30)
    @Pattern(regexp = "^$|^[A-Za-z0-9/-]{5,30}$", message = "PT number must be 5 to 30 letters, digits, / or -")
    private String professionalTaxNumber;
}
