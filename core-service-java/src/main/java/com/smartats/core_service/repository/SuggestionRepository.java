package com.smartats.core_service.repository;

import com.smartats.core_service.dto.SuggestionResponse;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/** The ai_suggestions table: proposals by the AI, and the recruiter's decisions on them. */
@Repository
public class SuggestionRepository {

    private static final String SELECT = """
            SELECT s.id, s.application_id, u.full_name AS candidate_name, j.id AS job_id, j.title AS job_title,
                   s.from_stage, s.to_stage, s.reason, s.model, s.status, s.created_at, s.decided_at
            FROM ai_suggestions s
            JOIN applications a ON a.id = s.application_id
            JOIN jobs j ON j.id = a.job_id
            JOIN users u ON u.id = a.candidate_id
            """;

    private final JdbcClient jdbc;

    public SuggestionRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Saves a PENDING suggestion. A second open one for the same application breaks a unique index. */
    public int insert(int applicationId, String fromStage, String toStage, String reason, String model,
                      int requestedBy, LocalDateTime now) {
        GeneratedKeyHolder key = new GeneratedKeyHolder();
        jdbc.sql("""
                        INSERT INTO ai_suggestions
                            (application_id, from_stage, to_stage, reason, model, requested_by, created_at)
                        VALUES (:app, :from, :to, :reason, :model, :by, :now)
                        """)
                .param("app", applicationId).param("from", fromStage).param("to", toStage)
                .param("reason", reason).param("model", model).param("by", requestedBy).param("now", now)
                .update(key, "id");
        return key.getKeyAs(Integer.class);
    }

    public Optional<SuggestionResponse> findById(int id) {
        return jdbc.sql(SELECT + "WHERE s.id = :id").param("id", id).query(SuggestionRepository::map).optional();
    }

    /** Open suggestions on this recruiter's own jobs, oldest first (the queue to work through). */
    public List<SuggestionResponse> findPendingForRecruiter(int recruiterId, int limit) {
        return jdbc.sql(SELECT + "WHERE s.status = 'PENDING' AND j.recruiter_id = :rid ORDER BY s.created_at, s.id LIMIT :n")
                .param("rid", recruiterId).param("n", limit)
                .query(SuggestionRepository::map).list();
    }

    /**
     * Records a decision, only if the suggestion is still PENDING. Returns false if someone else
     * decided first (two clicks, two tabs): the database settles the race, not the Java code.
     */
    public boolean decide(int id, String status, int decidedBy, LocalDateTime now) {
        return jdbc.sql("""
                        UPDATE ai_suggestions SET status = :status, decided_by = :by, decided_at = :now
                        WHERE id = :id AND status = 'PENDING'
                        """)
                .param("status", status).param("by", decidedBy).param("now", now).param("id", id)
                .update() == 1;
    }

    private static SuggestionResponse map(ResultSet rs, int row) throws SQLException {
        return new SuggestionResponse(rs.getInt("id"), rs.getInt("application_id"), rs.getString("candidate_name"),
                rs.getInt("job_id"), rs.getString("job_title"), rs.getString("from_stage"), rs.getString("to_stage"),
                rs.getString("reason"), rs.getString("model"), rs.getString("status"),
                rs.getObject("created_at", LocalDateTime.class), rs.getObject("decided_at", LocalDateTime.class));
    }
}
