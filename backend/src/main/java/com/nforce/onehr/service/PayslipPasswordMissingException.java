package com.nforce.onehr.service;

/** Password protection is on for the pay group but the employee has no PAN, the password: no PDF is made rather than an open one. */
public class PayslipPasswordMissingException extends IllegalStateException {
    public PayslipPasswordMissingException(String message) {
        super(message);
    }
}
