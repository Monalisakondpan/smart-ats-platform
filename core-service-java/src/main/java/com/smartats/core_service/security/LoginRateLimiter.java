package com.smartats.core_service.security;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Slows down password guessing by counting FAILED logins in a sliding time window.
 *
 * <p>Two limits:
 * <ul>
 *   <li>per account AND address (default 5): someone guessing one person's password. Keyed on both,
 *       so an attacker elsewhere cannot lock the real user out by typing their email wrong on purpose.</li>
 *   <li>per address (default 20): one machine trying many different accounts.</li>
 * </ul>
 * A successful login clears that account's count. Blocked attempts are refused before the password
 * is checked, so even the right password does not work during a block: guessing becomes pointless.
 *
 * <p>Kept in memory: right for one instance. With several instances behind a load balancer,
 * the counts would move to a shared store (Redis), otherwise each instance counts separately.
 * Limit: many machines guessing one account slowly stay under both limits. bcrypt makes each guess
 * slow, and the PossiblePasswordGuessing alert still shows the spike.
 */
@Component
public class LoginRateLimiter {

    /** Stop remembering more keys than this; expired ones are cleared first. Bounds memory under attack. */
    private static final int MAX_KEYS = 100_000;

    private final int maxPerAccount;
    private final int maxPerAddress;
    private final Duration window;
    private final Clock clock;
    private final ConcurrentHashMap<String, Deque<Instant>> failures = new ConcurrentHashMap<>();

    @Autowired
    public LoginRateLimiter(@Value("${app.auth.login.max-failures-per-account:5}") int maxPerAccount,
                            @Value("${app.auth.login.max-failures-per-address:20}") int maxPerAddress,
                            @Value("${app.auth.login.window-minutes:15}") int windowMinutes) {
        this(maxPerAccount, maxPerAddress, Duration.ofMinutes(windowMinutes), Clock.systemUTC());
    }

    /** For tests: a fake clock lets them jump forward in time instead of waiting. */
    public LoginRateLimiter(int maxPerAccount, int maxPerAddress, Duration window, Clock clock) {
        this.maxPerAccount = maxPerAccount;
        this.maxPerAddress = maxPerAddress;
        this.window = window;
        this.clock = clock;
    }

    /** 0 if this login may be tried now, otherwise how many seconds until it may. */
    public long secondsUntilAllowed(String email, String address) {
        Instant now = clock.instant();
        return Math.max(wait(accountKey(email, address), maxPerAccount, now),
                wait(addressKey(address), maxPerAddress, now));
    }

    public void recordFailure(String email, String address) {
        Instant now = clock.instant();
        if (failures.size() >= MAX_KEYS) {
            // Same per-key locking as everywhere else (computeIfPresent), so no clash with other logins.
            for (String key : failures.keySet()) {
                failures.computeIfPresent(key, (k, times) -> {
                    prune(times, now);
                    return times.isEmpty() ? null : times;
                });
            }
        }
        for (String key : new String[] {accountKey(email, address), addressKey(address)}) {
            failures.compute(key, (k, times) -> {
                Deque<Instant> list = times == null ? new ArrayDeque<>() : times;
                prune(list, now);
                list.addLast(now);
                return list;
            });
        }
    }

    /** The right password: forget this account's failures (the address count stays). */
    public void recordSuccess(String email, String address) {
        failures.remove(accountKey(email, address));
    }

    private long wait(String key, int limit, Instant now) {
        long[] seconds = {0};
        failures.computeIfPresent(key, (k, times) -> {
            prune(times, now);
            if (times.size() >= limit) {
                // Allowed again once the oldest failure falls out of the window.
                Instant freeAt = times.peekFirst().plus(window);
                seconds[0] = Math.max(1, Duration.between(now, freeAt).toSeconds());
            }
            return times.isEmpty() ? null : times; // returning null removes the key
        });
        return seconds[0];
    }

    private void prune(Deque<Instant> times, Instant now) {
        Instant cutoff = now.minus(window);
        while (!times.isEmpty() && !times.peekFirst().isAfter(cutoff)) {
            times.removeFirst();
        }
    }

    private static String accountKey(String email, String address) {
        String normalized = email == null ? "" : email.trim().toLowerCase(Locale.ROOT);
        return "account:" + normalized + "|" + address;
    }

    private static String addressKey(String address) {
        return "address:" + address;
    }
}
