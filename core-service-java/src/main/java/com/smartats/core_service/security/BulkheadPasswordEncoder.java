package com.smartats.core_service.security;

import com.smartats.core_service.exception.ServiceBusyException;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * A bulkhead around password hashing. bcrypt is slow on purpose (about 60 ms of CPU per hash, so
 * stolen hashes are slow to crack). A flood of sign-ups or logins could therefore use every core
 * and slow down ALL requests: measured, the service collapsed at about 128 sign-ups per second
 * (docs/performance.md).
 *
 * At most maxConcurrent hashes run at once, so the remaining cores stay free for everything else.
 * A request that cannot start a hash within maxWaitMillis gets 503 "busy, try again" at once,
 * instead of waiting: waiting requests would hold web server threads, which is the same collapse
 * in another form. Like the watertight compartments (bulkheads) of a ship, one flooded part does
 * not sink the rest.
 */
public class BulkheadPasswordEncoder implements PasswordEncoder {

    /** Hashes are short, so a busy caller is told to come back after a second. */
    static final long RETRY_AFTER_SECONDS = 1;

    private final PasswordEncoder delegate;
    private final Semaphore permits;
    private final long maxWaitMillis;
    private final Runnable onTurnedAway;

    public BulkheadPasswordEncoder(PasswordEncoder delegate, int maxConcurrent, long maxWaitMillis,
                                   Runnable onTurnedAway) {
        if (maxConcurrent < 1) {
            throw new IllegalArgumentException("maxConcurrent must be at least 1");
        }
        this.delegate = delegate;
        this.permits = new Semaphore(maxConcurrent, true); // fair: first come, first served
        this.maxWaitMillis = maxWaitMillis;
        this.onTurnedAway = onTurnedAway;
    }

    @Override
    public String encode(CharSequence rawPassword) {
        return limited(() -> delegate.encode(rawPassword));
    }

    @Override
    public boolean matches(CharSequence rawPassword, String encodedPassword) {
        return limited(() -> delegate.matches(rawPassword, encodedPassword));
    }

    @Override
    public boolean upgradeEncoding(String encodedPassword) {
        return delegate.upgradeEncoding(encodedPassword); // reads the hash's settings, no hashing
    }

    private <T> T limited(Supplier<T> hashing) {
        boolean started;
        try {
            started = permits.tryAcquire(maxWaitMillis, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            started = false;
        }
        if (!started) {
            onTurnedAway.run();
            throw new ServiceBusyException(RETRY_AFTER_SECONDS);
        }
        try {
            return hashing.get();
        } finally {
            permits.release(); // always, even if hashing failed
        }
    }
}
