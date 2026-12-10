package com.smartats.core_service.exception;

import org.springframework.http.HttpStatus;

/** 429: this user asked too often in a short time. Retry-After says when to try again. */
public class RateLimitedException extends RetryLaterException {

    private static final long serialVersionUID = 1L;

    public RateLimitedException(String message, long retryAfterSeconds) {
        super(HttpStatus.TOO_MANY_REQUESTS, message, retryAfterSeconds);
    }
}
