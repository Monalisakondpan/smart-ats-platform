package com.smartats.core_service.observability;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * Every business metric the core service publishes, in one place.
 *
 * <p>Prometheus reads them from /actuator/prometheus (internal port 8081). Dots become
 * underscores and counters get "_total", e.g. ats.logins becomes ats_logins_total.
 * Spring adds the technical ones by itself (response time per endpoint, memory, DB pool).
 *
 * <p>Labels ("tags") are only ever small fixed sets (success/failure, a stage name).
 * Never a user id or an email: every distinct label value is a separate time series,
 * so unbounded values would blow up Prometheus' memory, and would leak personal data.
 */
@Component
public class AtsMetrics {

    private final Counter applicationsSubmitted;
    private final Counter queueFailures;
    private final Counter loginSuccesses;
    private final Counter loginFailures;
    private final Counter loginsBlocked;
    private final Counter hashingTurnedAway;
    private final Counter accountsDeleted;
    private final MeterRegistry registry;

    public AtsMetrics(MeterRegistry registry) {
        this.registry = registry;
        this.applicationsSubmitted = Counter.builder("ats.applications.submitted")
                .description("Applications saved (resume stored, row created)")
                .register(registry);
        this.queueFailures = Counter.builder("ats.applications.queue.failures")
                .description("Applications that could not be sent to the scoring queue")
                .register(registry);
        this.loginSuccesses = login("success");
        this.loginFailures = login("failure");
        this.loginsBlocked = login("blocked");
        this.hashingTurnedAway = Counter.builder("ats.password.hashing.rejected")
                .description("Sign-ups/logins answered 503 because too many password hashes were running")
                .register(registry);
        this.accountsDeleted = Counter.builder("ats.accounts.deleted")
                .description("Candidate accounts erased by their owner (\"delete my data\")")
                .register(registry);
        // Create every stage counter at 0 now. A counter that first appears already at 1 has no
        // earlier value to compare with, so Prometheus' increase() would miss the first move.
        for (String stage : List.of("SCREENING", "INTERVIEW", "OFFER", "REJECTED")) {
            stageCounter(stage);
        }
        // The same for the assistant's counters, so its first question shows up on the graphs too.
        for (String outcome : List.of("answered", "step_limit")) {
            assistantQuestionCounter(outcome);
        }
        assistantTokens();
        for (String event : List.of("created", "approved", "declined", "outdated")) {
            aiSuggestionCounter(event);
        }
        for (String tool : List.of("list_my_jobs", "get_ranked_candidates", "get_ai_analysis", "search_resumes",
                "suggest_stage_change")) {
            assistantToolCounter(tool, true);
            assistantToolCounter(tool, false);
        }
        for (String channel : List.of("email", "webhook")) {
            for (String outcome : List.of("sent", "retry", "failed")) {
                notificationCounter(channel, outcome);
            }
        }
    }

    /** A notification delivery from the outbox: sent, will retry, or failed for good (fixed sets). */
    public void notification(String channel, String outcome) {
        notificationCounter(channel, outcome).increment();
    }

    private Counter notificationCounter(String channel, String outcome) {
        return Counter.builder("ats.notifications").description("Outbox deliveries (email, webhook) by outcome")
                .tag("channel", channel).tag("outcome", outcome).register(registry);
    }

    public void applicationSubmitted() {
        applicationsSubmitted.increment();
    }

    public void queueFailure() {
        queueFailures.increment();
    }

    /** A rising failure count with few successes is the sign of password guessing. */
    public void login(boolean succeeded) {
        (succeeded ? loginSuccesses : loginFailures).increment();
    }

    /** Refused by the rate limit before the password was even checked. */
    public void loginBlocked() {
        loginsBlocked.increment();
    }

    /** The password-hashing bulkhead was full: the request got 503 "busy, try again". */
    public void hashingTurnedAway() {
        hashingTurnedAway.increment();
    }

    /** A candidate erased their account and everything made from it. */
    public void accountDeleted() {
        accountsDeleted.increment();
    }

    /** One resume search; byMeaning false = the embedding service was down, words only. */
    public void resumeSearch(boolean byMeaning) {
        Counter.builder("ats.search.requests")
                .description("Resume searches, by mode (hybrid = meaning + words)")
                .tag("mode", byMeaning ? "hybrid" : "words_only")
                .register(registry)
                .increment();
    }

    /** One assistant question: outcome (answered | step_limit) and the tokens it used. */
    public void assistantQuestion(String outcome, int tokens) {
        assistantQuestionCounter(outcome).increment();
        assistantTokens().increment(tokens);
    }

    /** An AI suggestion's life: created, then approved, declined or outdated (a fixed set). */
    public void aiSuggestion(String event) {
        aiSuggestionCounter(event).increment();
    }

    private Counter aiSuggestionCounter(String event) {
        return Counter.builder("ats.ai.suggestions").description("AI suggestions: created and what recruiters decided")
                .tag("event", event).register(registry);
    }

    private Counter assistantQuestionCounter(String outcome) {
        return Counter.builder("ats.assistant.questions").description("Questions to the AI assistant, by outcome")
                .tag("outcome", outcome).register(registry);
    }

    private Counter assistantTokens() {
        return Counter.builder("ats.assistant.tokens").description("Model tokens used by the AI assistant")
                .register(registry);
    }

    /** Tool names are a fixed set of four (anything else is "unknown"), so they are safe as a label. */
    public void assistantToolCall(String tool, boolean ok) {
        assistantToolCounter(tool, ok).increment();
    }

    private Counter assistantToolCounter(String tool, boolean ok) {
        return Counter.builder("ats.assistant.tool.calls").description("Tools run for the AI assistant")
                .tag("tool", tool).tag("ok", String.valueOf(ok)).register(registry);
    }

    /** Stage names come from StageRules, a fixed set of five, so they are safe as a label. */
    public void stageChanged(String toStage) {
        stageCounter(toStage).increment();
    }

    private Counter stageCounter(String stage) {
        return Counter.builder("ats.stage.changes")
                .description("Applications moved to a new stage by a recruiter")
                .tag("to", stage)
                .register(registry); // returns the existing counter after the first time
    }

    private Counter login(String outcome) {
        return Counter.builder("ats.logins")
                .description("Login attempts")
                .tag("outcome", outcome)
                .register(registry);
    }
}
