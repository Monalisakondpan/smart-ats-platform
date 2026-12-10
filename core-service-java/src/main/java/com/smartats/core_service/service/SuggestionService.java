package com.smartats.core_service.service;

import com.smartats.core_service.dto.SuggestionResponse;
import com.smartats.core_service.exception.ApiException;
import com.smartats.core_service.model.Application;
import com.smartats.core_service.observability.AtsMetrics;
import com.smartats.core_service.repository.SuggestionRepository;
import com.smartats.core_service.security.AuthUser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Human in the loop: the AI proposes, a person decides. A suggestion changes nothing by itself;
 * only approve() moves the candidate, through the same stage rules as a manual move.
 */
@Service
public class SuggestionService {

    /** The AI may suggest moving someone forward, never rejecting them or making an offer. */
    public static final Set<String> AI_MAY_SUGGEST = Set.of("SCREENING", "INTERVIEW");
    static final int MIN_REASON = 10;
    static final int MAX_REASON = 400;
    static final int MAX_LISTED = 50;

    private static final Logger log = LoggerFactory.getLogger(SuggestionService.class);

    private final SuggestionRepository suggestions;
    private final ApplicationService applications;
    private final AtsMetrics metrics;
    private final Clock clock;

    public SuggestionService(SuggestionRepository suggestions, ApplicationService applications, AtsMetrics metrics,
                             Clock clock) {
        this.suggestions = suggestions;
        this.applications = applications;
        this.metrics = metrics;
        this.clock = clock;
    }

    /** Called by the assistant's tool. Checks everything a manual move would, then saves a proposal. */
    public SuggestionResponse suggest(AuthUser recruiter, int applicationId, String toStage, String reason,
                                      String model) {
        Application app = applications.requireRecruiterAccess(applicationId, recruiter); // 404 if not theirs
        String target = toStage == null ? "" : toStage.strip().toUpperCase(Locale.ROOT);
        if (!AI_MAY_SUGGEST.contains(target)) {
            throw ApiException.badRequest("The assistant may only suggest SCREENING or INTERVIEW. "
                    + "Rejections and offers are decided by the recruiter alone.");
        }
        StageRules.requireValidTransition(app.getStage(), target); // the same pipeline rules
        String why = reason == null ? "" : reason.strip();
        if (why.length() < MIN_REASON || why.length() > MAX_REASON) {
            throw ApiException.badRequest("Give a reason of " + MIN_REASON + " to " + MAX_REASON + " characters.");
        }
        int id;
        try {
            id = suggestions.insert(applicationId, app.getStage(), target, why, model, recruiter.id(),
                    LocalDateTime.now(clock));
        } catch (DuplicateKeyException e) {
            throw new ApiException(HttpStatus.CONFLICT, "There is already a suggestion awaiting approval for this candidate.");
        }
        metrics.aiSuggestion("created");
        log.info("AI suggestion {} created: application {} {} -> {}", id, applicationId, app.getStage(), target);
        return suggestions.findById(id).orElseThrow();
    }

    public List<SuggestionResponse> pending(AuthUser recruiter) {
        requireRecruiter(recruiter);
        return suggestions.findPendingForRecruiter(recruiter.id(), MAX_LISTED);
    }

    /**
     * The recruiter approves: the candidate moves, and the decision is recorded, in one transaction
     * (both happen or neither). If the candidate was moved in the meantime, the suggestion is
     * marked OUTDATED instead and nothing moves.
     */
    @Transactional
    public SuggestionResponse approve(int id, AuthUser recruiter) {
        SuggestionResponse suggestion = requireOpen(id, recruiter);
        Application app = applications.requireRecruiterAccess(suggestion.applicationId(), recruiter);
        LocalDateTime now = LocalDateTime.now(clock);
        if (!app.getStage().equals(suggestion.fromStage())) {
            record(id, "OUTDATED", recruiter, now);
            log.info("AI suggestion {} outdated: application {} is now {}", id, app.getId(), app.getStage());
            return suggestions.findById(id).orElseThrow();
        }
        record(id, "APPROVED", recruiter, now);
        applications.updateStage(suggestion.applicationId(), suggestion.toStage(), recruiter);
        log.info("AI suggestion {} approved by user {}", id, recruiter.id());
        return suggestions.findById(id).orElseThrow();
    }

    /** The recruiter declines: nothing moves; the decision is recorded. */
    public SuggestionResponse decline(int id, AuthUser recruiter) {
        requireOpen(id, recruiter);
        record(id, "DECLINED", recruiter, LocalDateTime.now(clock));
        log.info("AI suggestion {} declined by user {}", id, recruiter.id());
        return suggestions.findById(id).orElseThrow();
    }

    private SuggestionResponse requireOpen(int id, AuthUser recruiter) {
        requireRecruiter(recruiter);
        SuggestionResponse suggestion = suggestions.findById(id)
                .orElseThrow(() -> ApiException.notFound("Suggestion not found."));
        applications.requireRecruiterAccess(suggestion.applicationId(), recruiter); // same 404 if not theirs
        if (!"PENDING".equals(suggestion.status())) {
            throw new ApiException(HttpStatus.CONFLICT, "This suggestion was already " + suggestion.status().toLowerCase(Locale.ROOT) + ".");
        }
        return suggestion;
    }

    private void record(int id, String status, AuthUser recruiter, LocalDateTime now) {
        if (!suggestions.decide(id, status, recruiter.id(), now)) {
            throw new ApiException(HttpStatus.CONFLICT, "This suggestion was decided a moment ago.");
        }
        metrics.aiSuggestion(status.toLowerCase(Locale.ROOT));
    }

    private static void requireRecruiter(AuthUser user) {
        if (user == null || !user.isRecruiter()) {
            throw new ApiException(HttpStatus.FORBIDDEN, "Only recruiters can see AI suggestions.");
        }
    }
}
