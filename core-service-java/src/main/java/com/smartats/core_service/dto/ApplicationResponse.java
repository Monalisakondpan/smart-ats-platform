package com.smartats.core_service.dto;

import java.math.BigDecimal;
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
        LocalDateTime appliedAt) {
}
