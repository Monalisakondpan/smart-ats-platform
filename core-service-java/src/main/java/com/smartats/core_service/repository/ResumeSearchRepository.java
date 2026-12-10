package com.smartats.core_service.repository;

import com.smartats.core_service.dto.ResumeSearchResponse.Hit;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.List;

/**
 * Hybrid search over resume passages, in one SQL query:
 * <ol>
 *   <li>by meaning: the passages whose embedding is closest to the question's (pgvector, cosine);</li>
 *   <li>by words: Postgres full-text search, ranked by ts_rank_cd;</li>
 *   <li>Reciprocal Rank Fusion: each list gives 1/(60 + position); a passage high in both wins.
 *       It needs no tuning between the two very different scores.</li>
 * </ol>
 * Only applications to the given recruiter's own jobs are ever searched (least privilege).
 */
@Repository
public class ResumeSearchRepository {

    private static final String SQL = """
            WITH scope AS (
                SELECT a.id FROM applications a JOIN jobs j ON j.id = a.job_id
                WHERE j.recruiter_id = :recruiterId AND (CAST(:jobId AS int) IS NULL OR j.id = :jobId)
            ),
            by_meaning AS (
                SELECT c.id, row_number() OVER (ORDER BY c.embedding <=> CAST(:vector AS vector)) AS pos
                FROM resume_chunks c
                WHERE CAST(:vector AS vector) IS NOT NULL
                  AND c.application_id IN (SELECT id FROM scope)
                  AND c.embedding <=> CAST(:vector AS vector) <= :maxDistance
                ORDER BY c.embedding <=> CAST(:vector AS vector)
                LIMIT 50
            ),
            -- The question's important words (stemmed, stop words removed), joined with OR: a passage
            -- needs any of them, and one with more of them ranks higher. Requiring ALL words found
            -- nothing for questions like "payment systems backend" (measured by evals/run_evals.py).
            -- Each word is quoted, so nothing in the question is read as query syntax.
            words AS (
                SELECT to_tsquery('simple', string_agg(quote_literal(lexeme), ' | ')) AS q
                FROM unnest(tsvector_to_array(to_tsvector('english', :query))) AS lexeme
            ),
            by_words AS (
                SELECT c.id, row_number() OVER (ORDER BY ts_rank_cd(c.content_tsv, w.q) DESC) AS pos
                FROM resume_chunks c, words w
                WHERE w.q IS NOT NULL AND c.content_tsv @@ w.q AND c.application_id IN (SELECT id FROM scope)
                ORDER BY ts_rank_cd(c.content_tsv, w.q) DESC
                LIMIT 50
            ),
            fused AS (
                SELECT id, sum(1.0 / (60 + pos)) AS score,
                       bool_or(source = 'meaning') AS meaning, bool_or(source = 'words') AS words
                FROM (SELECT id, pos, 'meaning' AS source FROM by_meaning
                      UNION ALL SELECT id, pos, 'words' FROM by_words) ranked
                GROUP BY id
            ),
            best_per_resume AS (
                SELECT DISTINCT ON (c.application_id) c.application_id, c.content, f.score, f.meaning, f.words
                FROM fused f JOIN resume_chunks c ON c.id = f.id
                ORDER BY c.application_id, f.score DESC
            )
            SELECT b.application_id, a.job_id, j.title, u.full_name, a.stage, b.content,
                   CASE WHEN b.meaning AND b.words THEN 'BOTH' WHEN b.meaning THEN 'MEANING' ELSE 'WORDS' END AS matched_by
            FROM best_per_resume b
            JOIN applications a ON a.id = b.application_id
            JOIN jobs j ON j.id = a.job_id
            JOIN users u ON u.id = a.candidate_id
            ORDER BY b.score DESC, b.application_id
            LIMIT :limit
            """;

    private final JdbcClient jdbc;

    public ResumeSearchRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * @param vector      the question's embedding as pgvector text, or null to search by words only
     * @param maxDistance cosine distance above which a passage is not similar enough to count
     */
    public List<Hit> search(int recruiterId, Integer jobId, String query, String vector,
                            double maxDistance, int limit) {
        return jdbc.sql(SQL)
                .param("recruiterId", recruiterId)
                .param("jobId", jobId)
                .param("query", query)
                .param("vector", vector)
                .param("maxDistance", maxDistance)
                .param("limit", limit)
                .query((rs, n) -> new Hit(rs.getInt("application_id"), rs.getInt("job_id"), rs.getString("title"),
                        rs.getString("full_name"), rs.getString("stage"), rs.getString("content"),
                        rs.getString("matched_by")))
                .list();
    }
}
