package com.smartats.core_service.dto;

import java.util.List;

/** Only these fields can be set when creating a job. The client cannot choose the id or status. */
public record CreateJobRequest(
        Integer recruiterId,
        String title,
        String description,
        List<String> requiredSkills) {
}