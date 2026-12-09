package com.smartats.core_service.dto;

import java.time.LocalDateTime;

/**
 * What a CANDIDATE sees about their own application.
 * Deliberately leaves out the match score and matched skills: those are the recruiter's
 * private assessment, and showing them would let people tune resumes to beat the scorer.
 */
public record MyApplicationResponse(
        Integer id,
        Integer jobId,
        String jobTitle,
        String jobStatus,
        String stage,
        LocalDateTime appliedAt) {
}
