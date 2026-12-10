package com.smartats.core_service.service;

import com.smartats.core_service.dto.AiAnalysisResponse;
import com.smartats.core_service.dto.AiAnalysisResponse.SkillVerdict;
import com.smartats.core_service.repository.AiAnalysisRepository;
import com.smartats.core_service.security.AuthUser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;

@Service
public class AiAnalysisService {

    private static final Logger log = LoggerFactory.getLogger(AiAnalysisService.class);
    private static final Set<String> VERDICTS = Set.of("FOUND", "NOT_FOUND", "UNVERIFIED");

    private final ApplicationService applications;
    private final AiAnalysisRepository repository;
    private final JsonMapper json;
    private final Clock clock;

    public AiAnalysisService(ApplicationService applications, AiAnalysisRepository repository,
                             JsonMapper json, Clock clock) {
        this.applications = applications;
        this.repository = repository;
        this.json = json;
        this.clock = clock;
    }

    /** Only the recruiter who owns the job; everyone else gets 404, as for the resume itself. */
    public AiAnalysisResponse getForRecruiter(Integer applicationId, AuthUser recruiter) {
        applications.requireRecruiterAccess(applicationId, recruiter);
        return repository.findByApplicationId(applicationId)
                .map(this::toResponse)
                .orElseGet(AiAnalysisResponse::notAvailable);
    }

    private AiAnalysisResponse toResponse(AiAnalysisRepository.Row row) {
        boolean done = "DONE".equals(row.status());
        return new AiAnalysisResponse(
                row.status(),
                row.model(),
                row.promptVersion(),
                done ? row.summary() : null,
                done ? parseSkills(row.skillsJson()) : List.of(),
                done ? toInstant(row.updatedAt()) : null);
    }

    /**
     * The worker wrote this JSON, but it is still checked here: anything that is not one of the
     * three verdicts is shown as UNVERIFIED, and evidence is only ever shown for FOUND.
     */
    private List<SkillVerdict> parseSkills(String skillsJson) {
        if (skillsJson == null) {
            return List.of();
        }
        try {
            List<SkillVerdict> stored = json.readValue(skillsJson, new TypeReference<List<SkillVerdict>>() { });
            return stored.stream()
                    .filter(s -> s != null && s.skill() != null)
                    .map(s -> VERDICTS.contains(s.verdict()) ? s : new SkillVerdict(s.skill(), "UNVERIFIED", null))
                    .map(s -> "FOUND".equals(s.verdict()) ? s : new SkillVerdict(s.skill(), s.verdict(), null))
                    .toList();
        } catch (JacksonException e) {
            log.warn("Unreadable AI analysis skills JSON: {}", e.getOriginalMessage());
            return List.of();
        }
    }

    private Instant toInstant(LocalDateTime time) {
        return time == null ? null : time.atZone(clock.getZone()).toInstant();
    }
}
