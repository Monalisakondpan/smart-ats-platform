package com.smartats.core_service.dto;

import io.swagger.v3.oas.annotations.media.Schema;

/** The candidate's password, asked again before their account is erased. */
public record DeleteAccountRequest(
        @Schema(description = "The current password", requiredMode = Schema.RequiredMode.REQUIRED)
        String password) {
}
