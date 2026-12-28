package com.smartats.core_service.service;

import com.smartats.core_service.exception.ApiException;
import com.smartats.core_service.model.User;
import com.smartats.core_service.notification.EmailSender;
import com.smartats.core_service.repository.PasswordResetRepository;
import com.smartats.core_service.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Forgot password.
 *
 * <ul>
 *   <li>The answer to "send me a link" is the same whether or not the email has an account, and the
 *       email is sent in the background, so neither the words nor the time give that away.</li>
 *   <li>The link holds 32 random bytes. Only their SHA-256 hash is stored.</li>
 *   <li>A link works once, for {@code app.auth.reset.ttl-minutes}, and only the newest one works.</li>
 *   <li>At most {@code app.auth.reset.max-per-window} links per account per 15 minutes, so nobody can
 *       fill someone else's inbox.</li>
 *   <li>The secret is in the link's #fragment, which browsers never send to a server, so it does not end
 *       up in web server logs or Referer headers.</li>
 *   <li>A reset logs out every existing session (the user's session version goes up).</li>
 * </ul>
 */
@Service
public class PasswordResetService {

    private static final Logger log = LoggerFactory.getLogger(PasswordResetService.class);
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final int WINDOW_MINUTES = 15;

    private final UserRepository users;
    private final PasswordResetRepository tokens;
    private final PasswordEncoder passwordEncoder;
    private final EmailSender email;
    private final Clock clock;
    private final long ttlMinutes;
    private final int maxPerWindow;
    private final String portalUrl;
    private final String dashboardUrl;
    // Emails go out on their own threads, so a slow mail server never shows in the reply time.
    private final ExecutorService mailThreads = Executors.newVirtualThreadPerTaskExecutor();

    public PasswordResetService(UserRepository users, PasswordResetRepository tokens, PasswordEncoder passwordEncoder,
                                EmailSender email, Clock clock,
                                @Value("${app.auth.reset.ttl-minutes:30}") long ttlMinutes,
                                @Value("${app.auth.reset.max-per-window:3}") int maxPerWindow,
                                @Value("${app.notifications.portal-url:http://localhost:5173}") String portalUrl,
                                @Value("${app.notifications.dashboard-url:http://localhost:4200}") String dashboardUrl) {
        this.users = users;
        this.tokens = tokens;
        this.passwordEncoder = passwordEncoder;
        this.email = email;
        this.clock = clock;
        this.ttlMinutes = ttlMinutes;
        this.maxPerWindow = maxPerWindow;
        this.portalUrl = portalUrl;
        this.dashboardUrl = dashboardUrl;
    }

    public long ttlMinutes() {
        return ttlMinutes;
    }

    /** "Send me a reset link". Never says whether the account exists; never fails for an unknown email. */
    @Transactional
    public void requestReset(String rawEmail) {
        String cleanEmail = rawEmail == null ? "" : rawEmail.trim();
        if (cleanEmail.isEmpty() || cleanEmail.length() > 150) {
            throw ApiException.badRequest("Please enter your email address.");
        }
        LocalDateTime now = LocalDateTime.now(clock);
        tokens.deleteCreatedBefore(now.minusDays(1));

        Optional<User> found = users.findByEmailIgnoreCase(cleanEmail);
        if (found.isEmpty()) {
            log.info("Password reset asked for an email with no account");
            return;
        }
        User user = found.get();
        if (tokens.countSince(user.getId(), now.minusMinutes(WINDOW_MINUTES)) >= maxPerWindow) {
            log.warn("Password reset limit reached for user {}", user.getId());
            return; // same answer: the limit itself must not reveal that the account exists
        }

        byte[] secret = new byte[32];
        RANDOM.nextBytes(secret);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(secret);
        tokens.retireUnused(user.getId(), now);
        tokens.add(user.getId(), sha256(token), now.plusMinutes(ttlMinutes), now);

        String site = "CANDIDATE".equals(user.getRole()) ? portalUrl : dashboardUrl;
        String link = site + "/#reset=" + token;
        String to = user.getEmail();
        String name = user.getFullName();
        mailThreads.submit(() -> {
            try {
                email.sendPasswordReset(to, name, link, ttlMinutes);
                log.info("Password reset link sent to user {}", user.getId());
            } catch (RuntimeException e) {
                log.warn("Could not send the password reset email to user {}: {}", user.getId(),
                        e.getClass().getSimpleName());
            }
        });
    }

    /** Sets the new password if the link is valid, unused and not expired; then logs out every session. */
    @Transactional
    public void resetPassword(String token, String newPassword) {
        RegistrationRules.validatePassword(newPassword);
        if (token == null || token.isBlank() || token.length() > 100) {
            throw invalidLink();
        }
        LocalDateTime now = LocalDateTime.now(clock);
        int userId = tokens.use(sha256(token.trim()), now).orElseThrow(PasswordResetService::invalidLink);
        User user = users.findById(userId).orElseThrow(PasswordResetService::invalidLink);

        user.setPasswordHash(passwordEncoder.encode(newPassword));
        user.setSessionVersion(user.getSessionVersion() + 1); // every login token issued before now stops working
        users.save(user);
        tokens.retireUnused(userId, now);
        log.info("Password reset for user {}", userId);
    }

    private static ApiException invalidLink() {
        return ApiException.badRequest("This reset link is invalid, already used or expired. Please ask for a new one.");
    }

    static String sha256(String text) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
