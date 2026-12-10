package com.smartats.core_service.assistant;

import com.smartats.core_service.exception.RateLimitedException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * At most N questions per recruiter in a sliding window. Every question costs several model calls,
 * and the provider's free tier limits calls per minute, so one busy tab cannot use them all up.
 * In memory, like the login limiter: per container (see the runbook).
 */
@Component
public class AssistantRateLimiter {

    private final int maxQuestions;
    private final Duration window;
    private final Clock clock;
    private final Map<Integer, Deque<Instant>> asked = new ConcurrentHashMap<>();

    public AssistantRateLimiter(@Value("${app.assistant.max-questions:10}") int maxQuestions,
                                @Value("${app.assistant.window:5m}") Duration window,
                                Clock clock) {
        this.maxQuestions = maxQuestions;
        this.window = window;
        this.clock = clock;
    }

    /** Counts this question, or throws 429 with how long to wait. */
    public void check(int userId) {
        Instant now = clock.instant();
        Deque<Instant> times = asked.computeIfAbsent(userId, id -> new ArrayDeque<>());
        synchronized (times) {
            while (!times.isEmpty() && !times.peekFirst().isAfter(now.minus(window))) {
                times.pollFirst();
            }
            if (times.size() >= maxQuestions) {
                long wait = Math.max(1, Duration.between(now, times.peekFirst().plus(window)).toSeconds());
                throw new RateLimitedException("You have asked the assistant " + maxQuestions
                        + " questions in a short time. Try again in a few minutes.", wait);
            }
            times.addLast(now);
        }
    }
}
