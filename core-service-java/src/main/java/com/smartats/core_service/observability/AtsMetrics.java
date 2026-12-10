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
        // Create every stage counter at 0 now. A counter that first appears already at 1 has no
        // earlier value to compare with, so Prometheus' increase() would miss the first move.
        for (String stage : List.of("SCREENING", "INTERVIEW", "OFFER", "REJECTED")) {
            stageCounter(stage);
        }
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

    /** One resume search; byMeaning false = the embedding service was down, words only. */
    public void resumeSearch(boolean byMeaning) {
        Counter.builder("ats.search.requests")
                .description("Resume searches, by mode (hybrid = meaning + words)")
                .tag("mode", byMeaning ? "hybrid" : "words_only")
                .register(registry)
                .increment();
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
