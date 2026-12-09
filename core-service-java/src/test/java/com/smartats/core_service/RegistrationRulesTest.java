package com.smartats.core_service;

import com.smartats.core_service.exception.ApiException;
import com.smartats.core_service.service.RegistrationRules;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RegistrationRulesTest {

    @Test
    void cleansNameAndEmail() {
        RegistrationRules.Clean clean = RegistrationRules.validate("  Asha Rao ", "  Asha@Example.COM ", "long-enough-pw");
        assertEquals("Asha Rao", clean.fullName());
        assertEquals("asha@example.com", clean.email());
    }

    @Test
    void rejectsShortPassword() {
        assertThrows(ApiException.class, () -> RegistrationRules.validate("Asha", "a@b.co", "short"));
        assertThrows(ApiException.class, () -> RegistrationRules.validate("Asha", "a@b.co", null));
    }

    @Test
    void rejectsPasswordLongerThan72Bytes() {
        String tooLong = "a".repeat(73);
        assertThrows(ApiException.class, () -> RegistrationRules.validate("Asha", "a@b.co", tooLong));
        // 40 two-byte characters = 80 bytes, even though only 40 characters
        String multiByte = "\u00e9".repeat(40);
        assertThrows(ApiException.class, () -> RegistrationRules.validate("Asha", "a@b.co", multiByte));
    }

    @Test
    void acceptsPasswordOfExactly72Bytes() {
        RegistrationRules.validate("Asha", "a@b.co", "a".repeat(72));
    }

    @Test
    void rejectsBadEmails() {
        assertThrows(ApiException.class, () -> RegistrationRules.validate("Asha", "not-an-email", "long-enough-pw"));
        assertThrows(ApiException.class, () -> RegistrationRules.validate("Asha", "a@b", "long-enough-pw"));
        assertThrows(ApiException.class, () -> RegistrationRules.validate("Asha", "a b@c.com", "long-enough-pw"));
        assertThrows(ApiException.class, () -> RegistrationRules.validate("Asha", null, "long-enough-pw"));
    }

    @Test
    void rejectsMissingOrHugeName() {
        assertThrows(ApiException.class, () -> RegistrationRules.validate("  ", "a@b.co", "long-enough-pw"));
        assertThrows(ApiException.class, () -> RegistrationRules.validate("x".repeat(101), "a@b.co", "long-enough-pw"));
    }

    @Test
    void comparablePasswordCheck() {
        assertTrue(RegistrationRules.isComparable("normal"));
        assertFalse(RegistrationRules.isComparable(null));
        assertFalse(RegistrationRules.isComparable("a".repeat(73)));
    }
}
