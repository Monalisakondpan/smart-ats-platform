package com.smartats.core_service.dto;

import java.util.List;

/**
 * Only these fields can be set when creating a job.
 * The recruiter is the logged-in user, never taken from the request.
 */
public record CreateJobRequest(
        String title,
        String description,
        List<String> requiredSkills,
        /* The ATS pass mark, 0-100. Optional: Job.DEFAULT_PASS_MARK when left out. */
        Integer passMark) {
}
