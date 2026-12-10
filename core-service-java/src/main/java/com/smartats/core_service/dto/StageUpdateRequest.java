package com.smartats.core_service.dto;

import io.swagger.v3.oas.annotations.media.Schema;

/** Body of PATCH /api/applications/{id}/stage. */
public record StageUpdateRequest(
        @Schema(description = "The next stage", example = "INTERVIEW",
                allowableValues = {"SCREENING", "INTERVIEW", "OFFER", "REJECTED"})
        String stage) {
}
