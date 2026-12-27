package com.smartats.core_service;

import com.smartats.core_service.dto.ScoreBreakdown;
import com.smartats.core_service.service.ScoreBreakdowns;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** Reading the breakdown the Python scorer stores. */
class ScoreBreakdownsTest {

    // Exactly what resume-engine-python/jd_keywords.py writes (key order as Postgres returns JSONB).
    static final String STORED = """
            {"title": {"matched": ["Backend"], "missing": []},
             "weights": {"title": 0.1, "required": 0.7, "description": 0.2},
             "required": {"matched": ["Java", "Spring Boot"], "missing": ["PostgreSQL"]},
             "description": {"matched": ["Docker"], "missing": ["AWS", "CI/CD"]}}
            """;

    @Test
    void readsEveryPartAndTheWeights() {
        ScoreBreakdown b = ScoreBreakdowns.parse(STORED);
        assertEquals(0.7, b.weights().get("required"));
        assertEquals(List.of("Java", "Spring Boot"), b.required().matched());
        assertEquals(List.of("PostgreSQL"), b.required().missing());
        assertEquals(List.of("AWS", "CI/CD"), b.description().missing());
        assertEquals(List.of("Backend"), b.title().matched());
    }

    @Test
    void readsTheAiVerdictsAndTheKeywordScoreTheyChanged() {
        ScoreBreakdown b = ScoreBreakdowns.parse("""
                {"weights": {"required": 0.7}, "keyword_score": 100.0,
                 "required": {"matched": ["Java"], "missing": [], "ai": {"Java": "NOT_FOUND"}}}
                """);
        assertEquals("NOT_FOUND", b.required().ai().get("Java"));
        assertEquals(100.0, b.keywordScore());
    }

    @Test
    void anApplicationScoredBeforeBreakdownsExistedHasNone() {
        assertNull(ScoreBreakdowns.parse(null));
        assertNull(ScoreBreakdowns.parse("  "));
    }

    @Test
    void anUnreadableBreakdownIsIgnoredInsteadOfBreakingTheCandidateList() {
        assertNull(ScoreBreakdowns.parse("{not json"));
    }

    @Test
    void aFieldTheScorerAddsLaterDoesNotBreakReading() {
        ScoreBreakdown b = ScoreBreakdowns.parse("{\"version\": 2, \"required\": {\"matched\": [\"Java\"], \"missing\": []}}");
        assertEquals(List.of("Java"), b.required().matched());
    }
}
