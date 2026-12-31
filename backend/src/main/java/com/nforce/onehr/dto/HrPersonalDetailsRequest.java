package com.nforce.onehr.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import lombok.Data;

import java.time.LocalDate;

/**
 * HR's correction of an existing employee's basic personal details (their profile's Primary Details). Every field is
 * sent as it should be: a blank middle name, date of birth, gender or marital status clears it. Same name rules as
 * the employee's own edit ({@link UpdateProfileRequest}).
 */
@Data
public class HrPersonalDetailsRequest {
    @NotBlank(message = "First name is required")
    @Pattern(regexp = "^[A-Za-z]+(?:[ '.-][A-Za-z]+)*$",
            message = "Name can only contain letters, spaces, hyphens, apostrophes, and periods")
    private String firstName;
    @Pattern(regexp = "^$|^[A-Za-z]+(?:[ '.-][A-Za-z]+)*$",
            message = "Name can only contain letters, spaces, hyphens, apostrophes, and periods")
    private String middleName;
    @NotBlank(message = "Last name is required")
    @Pattern(regexp = "^[A-Za-z]+(?:[ '.-][A-Za-z]+)*$",
            message = "Name can only contain letters, spaces, hyphens, apostrophes, and periods")
    private String lastName;
    private LocalDate dateOfBirth;
    private String gender;
    private String maritalStatus;
}
