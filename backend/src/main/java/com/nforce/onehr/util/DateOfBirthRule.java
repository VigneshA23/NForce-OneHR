package com.nforce.onehr.util;

import java.time.LocalDate;

/** What a date of birth must satisfy wherever one is entered: Create Employee, HR corrections and My Profile. */
public final class DateOfBirthRule {

    /** Youngest age an employee can be. */
    public static final int MINIMUM_WORKING_AGE = 18;

    private DateOfBirthRule() {}

    public static void check(LocalDate dateOfBirth, LocalDate today) {
        if (dateOfBirth.isAfter(today)) {
            throw new IllegalArgumentException("Date of birth cannot be in the future.");
        }
        if (dateOfBirth.isAfter(today.minusYears(MINIMUM_WORKING_AGE))) {
            throw new IllegalArgumentException("The employee must be at least " + MINIMUM_WORKING_AGE + " years old.");
        }
    }
}
