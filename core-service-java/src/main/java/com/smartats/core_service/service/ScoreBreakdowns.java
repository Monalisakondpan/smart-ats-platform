package com.smartats.core_service.service;

import com.smartats.core_service.dto.ScoreBreakdown;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.json.JsonMapper;

/** Reads the score breakdown the Python scorer stores as JSON. */
public final class ScoreBreakdowns {

    private static final Logger log = LoggerFactory.getLogger(ScoreBreakdowns.class);

    // Tolerant on purpose: a field added by the scorer later must not break the candidate list.
    // snake_case: the scorer writes "keyword_score"; the Java record says keywordScore.
    private static final JsonMapper JSON = JsonMapper.builder()
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
            .build();

    private ScoreBreakdowns() {
    }

    /** The parsed breakdown, or null when there is none (scored before it existed) or it is unreadable. */
    public static ScoreBreakdown parse(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return JSON.readValue(json, ScoreBreakdown.class);
        } catch (JacksonException e) {
            log.warn("Unreadable score breakdown ignored: {}", e.getClass().getSimpleName());
            return null;
        }
    }
}
