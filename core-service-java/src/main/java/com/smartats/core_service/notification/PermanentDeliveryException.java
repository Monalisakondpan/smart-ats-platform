package com.smartats.core_service.notification;

/** Delivery failed in a way a retry cannot fix (bad address, a 4xx from the webhook). */
public class PermanentDeliveryException extends RuntimeException {

    public PermanentDeliveryException(String message) {
        super(message);
    }
}
