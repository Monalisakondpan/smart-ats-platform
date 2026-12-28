package com.smartats.core_service.dto;

/** The secret from the reset link, and the new password. */
public record ResetPasswordRequest(String token, String password) {
}
