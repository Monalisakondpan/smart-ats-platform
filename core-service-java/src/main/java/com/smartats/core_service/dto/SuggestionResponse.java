package com.smartats.core_service.dto;

import java.time.LocalDateTime;

/**
 * An AI suggestion and what happened to it.
 *
 * @param status PENDING (awaiting the recruiter), APPROVED, DECLINED, or OUTDATED (the candidate's
 *               stage had changed since the suggestion, so it no longer applies)
 */
public record SuggestionResponse(int id, int applicationId, String candidateName, int jobId, String jobTitle,
                                 String fromStage, String toStage, String reason, String model, String status,
                                 LocalDateTime createdAt, LocalDateTime decidedAt) {
}
