package com.smartats.core_service.repository;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.Optional;

/** password_reset_tokens. Holds only hashes of the secrets in the links, never the secrets. */
@Repository
public class PasswordResetRepository {

    private final JdbcClient jdbc;

    public PasswordResetRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void add(int userId, String tokenHash, LocalDateTime expiresAt, LocalDateTime now) {
        jdbc.sql("""
                INSERT INTO password_reset_tokens (user_id, token_hash, expires_at, created_at)
                VALUES (:user, :hash, :expires, :now)""")
                .param("user", userId).param("hash", tokenHash).param("expires", expiresAt).param("now", now)
                .update();
    }

    /** How many links this user asked for since then (the limit against filling someone's inbox). */
    public int countSince(int userId, LocalDateTime since) {
        return jdbc.sql("SELECT count(*) FROM password_reset_tokens WHERE user_id = :user AND created_at > :since")
                .param("user", userId).param("since", since)
                .query(Integer.class).single();
    }

    /** Only the newest link works: asking again switches off the earlier ones. */
    public void retireUnused(int userId, LocalDateTime now) {
        jdbc.sql("UPDATE password_reset_tokens SET used_at = :now WHERE user_id = :user AND used_at IS NULL")
                .param("now", now).param("user", userId)
                .update();
    }

    /**
     * Marks the link used and returns its user, in ONE statement: two clicks at the same moment
     * cannot both succeed. Empty when the link is unknown, used or expired.
     */
    public Optional<Integer> use(String tokenHash, LocalDateTime now) {
        return jdbc.sql("""
                UPDATE password_reset_tokens SET used_at = :now
                WHERE token_hash = :hash AND used_at IS NULL AND expires_at > :now
                RETURNING user_id""")
                .param("now", now).param("hash", tokenHash)
                .query(Integer.class).optional();
    }

    /** Old rows are of no use to anyone: removed so the table stays small. */
    public int deleteCreatedBefore(LocalDateTime cutoff) {
        return jdbc.sql("DELETE FROM password_reset_tokens WHERE created_at < :cutoff")
                .param("cutoff", cutoff)
                .update();
    }
}
