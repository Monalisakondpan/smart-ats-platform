package com.smartats.core_service;

import com.smartats.core_service.exception.GlobalExceptionHandler;
import com.smartats.core_service.exception.ServiceBusyException;
import com.smartats.core_service.security.BulkheadPasswordEncoder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BulkheadPasswordEncoderTest {

    /** A fake "bcrypt" that blocks until the test lets it finish, so we control what is running. */
    private static final class SlowEncoder implements PasswordEncoder {
        final CountDownLatch started = new CountDownLatch(1);
        final CountDownLatch finish = new CountDownLatch(1);
        volatile boolean fail;

        @Override
        public String encode(CharSequence raw) {
            started.countDown();
            await(finish);
            if (fail) {
                throw new IllegalStateException("hashing broke");
            }
            return "hash:" + raw;
        }

        @Override
        public boolean matches(CharSequence raw, String encoded) {
            return encode(raw).equals(encoded);
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Test
    void theHandlerTurnsBusyInto503WithRetryAfter() {
        var response = new GlobalExceptionHandler().handleRetryLater(new ServiceBusyException(1));

        assertEquals(503, response.getStatusCode().value());
        assertEquals("1", response.getHeaders().getFirst("Retry-After"));
        assertEquals("The service is busy right now. Please try again in a moment.",
                response.getBody().get("error"));
    }

    private final ExecutorService pool = Executors.newFixedThreadPool(2);
    private final AtomicInteger turnedAway = new AtomicInteger();

    @AfterEach
    void stop() {
        pool.shutdownNow();
    }

    @Test
    void whenEverySlotIsBusyTheNextCallerGets503RightAwayAndIsCounted() throws Exception {
        SlowEncoder slow = new SlowEncoder();
        BulkheadPasswordEncoder bulkhead = new BulkheadPasswordEncoder(slow, 1, 50, turnedAway::incrementAndGet);

        Future<String> first = pool.submit(() -> bulkhead.encode("one"));
        assertTrue(slow.started.await(5, TimeUnit.SECONDS)); // the only slot is now taken

        long before = System.nanoTime();
        ServiceBusyException busy = assertThrows(ServiceBusyException.class, () -> bulkhead.encode("two"));
        long waitedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - before);

        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, busy.getStatus());
        assertEquals(1, busy.getRetryAfterSeconds());
        assertEquals(1, turnedAway.get());
        assertTrue(waitedMs < 2_000, "waited only about the max wait, not for the hash: " + waitedMs + " ms");

        slow.finish.countDown();
        assertEquals("hash:one", first.get(5, TimeUnit.SECONDS)); // the first caller was not harmed
    }

    @Test
    void theSlotIsFreedAfterwardsEvenWhenHashingFails() {
        SlowEncoder broken = new SlowEncoder();
        broken.fail = true;
        broken.finish.countDown();
        BulkheadPasswordEncoder bulkhead = new BulkheadPasswordEncoder(broken, 1, 50, turnedAway::incrementAndGet);

        assertThrows(IllegalStateException.class, () -> bulkhead.encode("x"));
        assertThrows(IllegalStateException.class, () -> bulkhead.encode("y")); // not ServiceBusy: slot came back
        assertEquals(0, turnedAway.get());
    }

    @Test
    void withAFreeSlotItBehavesExactlyLikeBcrypt() {
        BulkheadPasswordEncoder bulkhead = new BulkheadPasswordEncoder(new BCryptPasswordEncoder(4), 2, 50,
                turnedAway::incrementAndGet);

        String hash = bulkhead.encode("correct horse");
        assertTrue(hash.startsWith("$2a$04$"));
        assertTrue(bulkhead.matches("correct horse", hash));
        assertFalse(bulkhead.matches("wrong", hash));
        assertEquals(0, turnedAway.get());
    }

    @Test
    void aLimitBelowOneIsRefused() {
        assertThrows(IllegalArgumentException.class,
                () -> new BulkheadPasswordEncoder(new BCryptPasswordEncoder(4), 0, 50, () -> { }));
    }
}
