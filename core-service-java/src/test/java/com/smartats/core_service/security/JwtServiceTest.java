package com.smartats.core_service.security;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class JwtServiceTest {

    private static final String SECRET = "unit-test-secret-that-is-long-enough-123456";

    private final JwtService service = new JwtService(SECRET, 60);

    @Test
    void validTokenGivesBackTheUserId() {
        String token = service.issue(5);
        assertEquals(Optional.of(5), service.parseUserId(token));
    }

    @Test
    void tokenCarriesTheSessionVersion() {
        assertEquals(Optional.of(new JwtService.Token(5, 3)), service.parse(service.issue(5, 3)));
        assertEquals(Optional.of(new JwtService.Token(5, 0)), service.parse(service.issue(5)));
    }

    @Test
    void tokenSignedWithAnotherSecretIsRejected() {
        JwtService other = new JwtService("another-secret-that-is-also-long-enough-999", 60);
        assertEquals(Optional.empty(), service.parseUserId(other.issue(5)));
    }

    @Test
    void changingTheUserIdInsideATokenIsRejected() {
        String[] mine = service.issue(1).split("\\.");
        String[] admin = service.issue(2).split("\\.");
        String forged = mine[0] + "." + admin[1] + "." + mine[2];
        assertEquals(Optional.empty(), service.parseUserId(forged));
    }

    @Test
    void expiredTokenIsRejected() {
        String old = service.issue(5, Instant.now().minus(2, ChronoUnit.HOURS));
        assertEquals(Optional.empty(), service.parseUserId(old));
    }

    @Test
    void garbageIsRejected() {
        assertEquals(Optional.empty(), service.parseUserId("not-a-token"));
        assertEquals(Optional.empty(), service.parseUserId(""));
        assertEquals(Optional.empty(), service.parseUserId("a.b.c"));
    }

    @Test
    void shortSecretStopsTheServerFromStarting() {
        assertThrows(IllegalStateException.class, () -> new JwtService("too-short", 60));
    }

    @Test
    void missingSecretStillWorksWithARandomKey() {
        JwtService random = new JwtService("", 60);
        assertEquals(Optional.of(7), random.parseUserId(random.issue(7)));
    }
}
