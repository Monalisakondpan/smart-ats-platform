package com.smartats.core_service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.smartats.core_service.security.LoginRateLimiter;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The login rate limit, with a fake clock so the tests can jump forward instead of waiting 15 minutes. */
class LoginRateLimiterTest {

    private static final String HOME = "10.0.0.1";
    private static final String ATTACKER = "203.0.113.9";

    /** A clock the test moves by hand. */
    static final class FakeClock extends Clock {
        private Instant now = Instant.parse("2026-01-01T09:00:00Z");

        void advance(Duration d) {
            now = now.plus(d);
        }

        @Override
        public Instant instant() {
            return now;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }
    }

    private FakeClock clock;
    private LoginRateLimiter limiter;

    @BeforeEach
    void setUp() {
        clock = new FakeClock();
        limiter = new LoginRateLimiter(5, 20, Duration.ofMinutes(15), clock);
    }

    private void fail(String email, String address, int times) {
        for (int i = 0; i < times; i++) {
            limiter.recordFailure(email, address);
        }
    }

    @Test
    void fourFailuresAreFineTheFifthBlocks() {
        fail("priya@smartats.com", HOME, 4);
        assertEquals(0, limiter.secondsUntilAllowed("priya@smartats.com", HOME));

        fail("priya@smartats.com", HOME, 1);
        assertEquals(15 * 60, limiter.secondsUntilAllowed("priya@smartats.com", HOME));
    }

    @Test
    void theBlockEndsWhenTheOldestFailureLeavesTheWindow() {
        fail("priya@smartats.com", HOME, 5);
        clock.advance(Duration.ofMinutes(10));
        assertEquals(5 * 60, limiter.secondsUntilAllowed("priya@smartats.com", HOME)); // 5 minutes left

        clock.advance(Duration.ofMinutes(5));
        assertEquals(0, limiter.secondsUntilAllowed("priya@smartats.com", HOME));
    }

    @Test
    void anAttackerElsewhereCannotLockTheRealUserOut() {
        fail("priya@smartats.com", ATTACKER, 5);

        assertTrue(limiter.secondsUntilAllowed("priya@smartats.com", ATTACKER) > 0);
        assertEquals(0, limiter.secondsUntilAllowed("priya@smartats.com", HOME)); // Priya still gets in
    }

    @Test
    void emailCapitalisationAndSpacesDoNotDodgeTheLimit() {
        fail("priya@smartats.com", HOME, 3);
        fail("  PRIYA@SmartATS.com ", HOME, 2);
        assertTrue(limiter.secondsUntilAllowed("Priya@smartats.com", HOME) > 0);
    }

    @Test
    void oneAddressTryingManyAccountsIsBlockedForAllOfThem() {
        for (int i = 0; i < 20; i++) {
            limiter.recordFailure("user" + i + "@example.com", ATTACKER); // never 5 on one account
        }
        assertTrue(limiter.secondsUntilAllowed("someone-new@example.com", ATTACKER) > 0);
        assertEquals(0, limiter.secondsUntilAllowed("someone-new@example.com", HOME));
    }

    @Test
    void theRightPasswordClearsThatAccountsFailures() {
        fail("priya@smartats.com", HOME, 4);
        limiter.recordSuccess("priya@smartats.com", HOME);
        fail("priya@smartats.com", HOME, 4);
        assertEquals(0, limiter.secondsUntilAllowed("priya@smartats.com", HOME)); // 4, not 8
    }
}
