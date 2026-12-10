package com.smartats.core_service.exception;

import org.springframework.http.HttpStatus;

/** 503: too much work of this kind at once right now. Nothing went wrong; try again shortly. */
public class ServiceBusyException extends RetryLaterException {

    private static final long serialVersionUID = 1L;

    public ServiceBusyException(long retryAfterSeconds) {
        super(HttpStatus.SERVICE_UNAVAILABLE, "The service is busy right now. Please try again in a moment.",
                retryAfterSeconds);
    }
}
