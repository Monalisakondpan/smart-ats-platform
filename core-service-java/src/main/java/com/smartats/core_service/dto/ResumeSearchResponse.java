package com.smartats.core_service.dto;

import java.util.List;

/**
 * @param byMeaning false when the embedding service was unavailable: results then match words only
 * @param results   the best passage of each matching resume, best first
 */
public record ResumeSearchResponse(String query, boolean byMeaning, List<Hit> results) {

    /**
     * @param matchedBy MEANING (similar meaning), WORDS (the same words) or BOTH
     * @param passage   the resume passage that matched, as stored in the index (contact details removed)
     */
    public record Hit(int applicationId, int jobId, String jobTitle, String candidateName,
                      String stage, String passage, String matchedBy) {
    }
}
