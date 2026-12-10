package com.smartats.core_service.exception;

import org.springframework.http.HttpStatus;

/** An error the caller can fix by waiting: the response carries a Retry-After header (seconds). */
public abstract class RetryLaterException extends ApiException {

    private static final long serialVersionUID = 1L;

    private final long retryAfterSeconds;

    protected RetryLaterException(HttpStatus status, String message, long retryAfterSeconds) {
        super(status, message);
        this.retryAfterSeconds = retryAfterSeconds;
    }

    public long getRetryAfterSeconds() {
        return retryAfterSeconds;
    }
}
