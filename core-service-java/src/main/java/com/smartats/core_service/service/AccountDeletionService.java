package com.smartats.core_service.service;

import com.smartats.core_service.exception.ApiException;
import com.smartats.core_service.model.User;
import com.smartats.core_service.observability.AtsMetrics;
import com.smartats.core_service.security.AuthUser;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * "Delete my data": a candidate erases their account and everything made from it.
 *
 * <p>One database transaction deletes the applications and the user. Every table made from an
 * application (AI analyses, search passages, the search queue, AI suggestions, pending emails and
 * webhooks) is declared ON DELETE CASCADE, so the database removes those rows itself and cannot
 * forget one. Resume files are deleted only AFTER the commit: if the transaction failed, the
 * account would still exist and must keep its files.
 *
 * <p>A resume still waiting in RabbitMQ is skipped quietly by the scorer when it finds the
 * application gone (it is not treated as a failure).
 */
@Service
public class AccountDeletionService {

    private static final Logger log = LoggerFactory.getLogger(AccountDeletionService.class);

    private final AuthService authService;
    private final JdbcClient jdbc;
    private final TransactionTemplate transaction;
    private final AtsMetrics metrics;
    private final Path uploadDir;

    public AccountDeletionService(AuthService authService, JdbcClient jdbc, TransactionTemplate transaction,
                                  AtsMetrics metrics, @Value("${app.upload-dir}") String uploadDirPath) {
        this.authService = authService;
        this.jdbc = jdbc;
        this.transaction = transaction;
        this.metrics = metrics;
        this.uploadDir = Paths.get(uploadDirPath).toAbsolutePath().normalize();
    }

    /** What was removed, for the log line and the tests (counts only, never personal data). */
    public record Deleted(int applications, int resumeFiles) { }

    /**
     * Erases the logged-in candidate after checking their password again, so nobody can do it
     * from a laptop someone left logged in. The check is the login check itself: the same
     * rate limit (429 after 5 wrong passwords) and the same "busy" protection apply.
     */
    public Deleted deleteOwnAccount(AuthUser user, String password, String clientAddress) {
        if (!"CANDIDATE".equals(user.role())) {
            // A recruiter owns jobs that other people's applications belong to: not self-service.
            throw new ApiException(HttpStatus.FORBIDDEN, "Only candidate accounts can be deleted here.");
        }
        User confirmed = authService.login(user.email(), password, clientAddress);
        if (!confirmed.getId().equals(user.id())) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "Invalid email or password.");
        }

        List<String> files = transaction.execute(status -> eraseRows(user.id()));
        int removed = deleteFiles(files);

        metrics.accountDeleted();
        log.info("Account {} deleted: {} applications, {} of {} resume files removed",
                user.id(), files.size(), removed, files.size());
        return new Deleted(files.size(), removed);
    }

    private List<String> eraseRows(int userId) {
        List<String> files = jdbc.sql("SELECT resume_file_path FROM applications WHERE candidate_id = :id")
                .param("id", userId)
                .query(String.class)
                .list();
        jdbc.sql("DELETE FROM applications WHERE candidate_id = :id").param("id", userId).update();
        int users = jdbc.sql("DELETE FROM users WHERE id = :id AND role = 'CANDIDATE'").param("id", userId).update();
        if (users != 1) {
            // Deleted by a second request at the same moment: roll back and say so.
            throw new ApiException(HttpStatus.CONFLICT, "This account was already deleted.");
        }
        return files;
    }

    /** Deletes the resume files; one that cannot be deleted is logged and the rest carry on. */
    private int deleteFiles(List<String> names) {
        int removed = 0;
        for (String name : names) {
            if (name == null || name.isBlank()) {
                continue;
            }
            Path path = uploadDir.resolve(name).normalize();
            if (!path.startsWith(uploadDir)) { // never delete outside the uploads folder
                log.warn("Skipped a resume path outside the uploads folder");
                continue;
            }
            try {
                if (Files.deleteIfExists(path)) {
                    removed++;
                }
            } catch (IOException e) {
                // The account is already gone, so this is not the user's problem: an operator's.
                log.error("Could not delete a resume file of a deleted account: {}", e.getClass().getSimpleName());
            }
        }
        return removed;
    }
}
