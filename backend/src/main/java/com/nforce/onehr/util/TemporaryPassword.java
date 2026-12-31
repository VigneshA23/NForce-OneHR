package com.nforce.onehr.util;

import java.security.SecureRandom;

/**
 * One-time passwords for new accounts and resets. Long enough not to be guessable: a reset clears the wrong-password
 * lockout, and anyone can ask for a reset, so the lockout alone would not protect a short one.
 */
public final class TemporaryPassword {

    // No 0/O or 1/l/I: people sometimes retype these from an email or a screen.
    private static final String ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789";
    private static final int RANDOM_LENGTH = 12;
    private static final SecureRandom RANDOM = new SecureRandom();

    private TemporaryPassword() {}

    public static String generate() {
        StringBuilder password = new StringBuilder("OneHR@");
        for (int i = 0; i < RANDOM_LENGTH; i++) password.append(ALPHABET.charAt(RANDOM.nextInt(ALPHABET.length())));
        return password.toString();
    }
}
