package com.smartats.core_service.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;

/** What the API sends to the browser. Does not expose the internal file path. */
public record ApplicationResponse(
        Integer id,
        Integer jobId,
        Integer candidateId,
        String candidateName,
        String candidateEmail,
        String stage,
        String parseStatus,
        BigDecimal matchScore,
        List<String> extractedSkills,
        LocalDateTime appliedAt,
        /*
         * Only for REJECTED: when the candidate starts to see it (until then they see the stage before).
         * An Instant ("...Z"), so every browser shows it in its own time zone.
         */
        Instant rejectionShownToCandidateAt,
        /* What the ATS decided: ADVANCED, NEEDS_REVIEW, REJECTED, OVERRIDDEN, or null before scoring. */
        String atsDecision,
        /* Matched and missing keywords per part of the job; null if scored before this existed. */
        ScoreBreakdown scoreBreakdown) {
}
