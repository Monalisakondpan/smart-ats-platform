package com.smartats.core_service.service;

import com.smartats.core_service.exception.ApiException;

import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.regex.Pattern;

/** Checks sign-up input. Plain code, easy to test. */
public final class RegistrationRules {

    public static final int MIN_PASSWORD_LENGTH = 10;
    // bcrypt only reads the first 72 bytes of a password, so longer ones are not allowed
    public static final int MAX_PASSWORD_BYTES = 72;

    private static final Pattern EMAIL = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");

    /** Cleaned values that are safe to save. */
    public record Clean(String fullName, String email) {
    }

    private RegistrationRules() {
    }

    public static Clean validate(String fullName, String email, String password) {
        String name = fullName == null ? "" : fullName.trim();
        if (name.isEmpty() || name.length() > 100) {
            throw ApiException.badRequest("Full name is required (max 100 characters).");
        }
        String cleanEmail = email == null ? "" : email.trim().toLowerCase(Locale.ROOT);
        if (cleanEmail.length() > 150 || !EMAIL.matcher(cleanEmail).matches()) {
            throw ApiException.badRequest("Please enter a valid email address.");
        }
        validatePassword(password);
        return new Clean(name, cleanEmail);
    }

    public static void validatePassword(String password) {
        if (password == null || password.length() < MIN_PASSWORD_LENGTH) {
            throw ApiException.badRequest("Password must be at least " + MIN_PASSWORD_LENGTH + " characters.");
        }
        if (password.getBytes(StandardCharsets.UTF_8).length > MAX_PASSWORD_BYTES) {
            throw ApiException.badRequest("Password is too long (max " + MAX_PASSWORD_BYTES + " bytes).");
        }
    }

    /** True if this password can even be compared (bcrypt rejects very long ones). */
    public static boolean isComparable(String password) {
        return password != null && password.getBytes(StandardCharsets.UTF_8).length <= MAX_PASSWORD_BYTES;
    }
}
