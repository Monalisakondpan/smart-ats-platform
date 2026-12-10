package com.smartats.core_service.exception;

import org.springframework.http.HttpStatus;

/** 429 Too Many Requests. The handler adds a Retry-After header, so clients know when to try again. */
public class TooManyAttemptsException extends ApiException {

    private static final long serialVersionUID = 1L;

    private final long retryAfterSeconds;

    public TooManyAttemptsException(long retryAfterSeconds) {
        // Same wording whether or not the email exists: no hint about which accounts are real.
        super(HttpStatus.TOO_MANY_REQUESTS, "Too many failed login attempts. Try again in "
                + minutes(retryAfterSeconds) + ".");
        this.retryAfterSeconds = retryAfterSeconds;
    }

    public long getRetryAfterSeconds() {
        return retryAfterSeconds;
    }

    private static String minutes(long seconds) {
        long m = Math.max(1, (seconds + 59) / 60); // round up: "in 0 minutes" would be wrong
        return m == 1 ? "1 minute" : m + " minutes";
    }
}
