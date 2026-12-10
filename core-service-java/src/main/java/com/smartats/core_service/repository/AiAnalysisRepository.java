package com.smartats.core_service.repository;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.Optional;

/**
 * Reads ai_analyses. The Python AI worker writes the table; Java only ever reads it.
 * Plain SQL instead of a JPA entity: one read-only query, and the skills column is JSON.
 */
@Repository
public class AiAnalysisRepository {

    /** One row as stored. skillsJson is the raw JSON array (null until DONE). */
    public record Row(String status, String model, String promptVersion, String summary,
                      String skillsJson, LocalDateTime updatedAt) {
    }

    private final JdbcClient jdbc;

    public AiAnalysisRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<Row> findByApplicationId(int applicationId) {
        return jdbc.sql("""
                        SELECT status, model, prompt_version, summary, skills::text AS skills, updated_at
                        FROM ai_analyses WHERE application_id = :id
                        """)
                .param("id", applicationId)
                .query((rs, n) -> new Row(rs.getString("status"), rs.getString("model"),
                        rs.getString("prompt_version"), rs.getString("summary"), rs.getString("skills"),
                        rs.getObject("updated_at", LocalDateTime.class)))
                .optional();
    }
}
