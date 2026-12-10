package com.smartats.core_service.dto;

import io.swagger.v3.oas.annotations.media.Schema;

/** Body of PATCH /api/jobs/{id}/status. */
public record JobStatusRequest(
        @Schema(description = "The job's new status", example = "CLOSED", allowableValues = {"OPEN", "CLOSED"})
        String status) {
}
