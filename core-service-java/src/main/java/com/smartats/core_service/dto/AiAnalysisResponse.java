package com.smartats.core_service.dto;

import java.time.Instant;
import java.util.List;

/**
 * The AI's reading of one resume, for the recruiter who owns the job. A suggestion only: the stage
 * never changes because of it. Candidates never see it (like the match score).
 *
 * @param status NOT_AVAILABLE (AI off, or the resume had no text), PENDING, DONE or FAILED
 * @param skills one entry per required skill of the job, in the job's order (empty unless DONE)
 */
public record AiAnalysisResponse(
        String status,
        String model,
        String promptVersion,
        String summary,
        List<SkillVerdict> skills,
        Instant analysedAt) {

    /**
     * @param verdict FOUND (quote checked against the resume), NOT_FOUND, or UNVERIFIED (the model
     *                said found, but its quote is not in the resume, so it is not trusted)
     * @param evidence the resume line that shows the skill; only for FOUND
     */
    public record SkillVerdict(String skill, String verdict, String evidence) {
    }

    public static AiAnalysisResponse notAvailable() {
        return new AiAnalysisResponse("NOT_AVAILABLE", null, null, null, List.of(), null);
    }
}
