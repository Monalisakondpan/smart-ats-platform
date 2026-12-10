package com.smartats.core_service.service;

import com.smartats.core_service.dto.RegisterRequest;
import com.smartats.core_service.exception.ApiException;
import com.smartats.core_service.exception.TooManyAttemptsException;
import com.smartats.core_service.model.User;
import com.smartats.core_service.observability.AtsMetrics;
import com.smartats.core_service.repository.UserRepository;
import com.smartats.core_service.security.LoginRateLimiter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import java.util.Optional;

@Service
public class AuthService {

    private static final Logger log = LoggerFactory.getLogger(AuthService.class);

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final AtsMetrics metrics;
    private final LoginRateLimiter rateLimiter;

    // A real hash we compare against when the email does not exist,
    // so a wrong email and a wrong password take the same time (no clue for attackers).
    private final String dummyHash;

    public AuthService(UserRepository userRepository, PasswordEncoder passwordEncoder, AtsMetrics metrics,
                       LoginRateLimiter rateLimiter) {
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.metrics = metrics;
        this.rateLimiter = rateLimiter;
        this.dummyHash = passwordEncoder.encode("not-a-real-password-for-timing-only");
    }

    /** Public sign-up creates a CANDIDATE only. Recruiters are added by an admin (least privilege). */
    public User register(RegisterRequest request) {
        if (request == null) {
            throw ApiException.badRequest("Request body is required.");
        }
        // The role is fixed here, never read from the request.
        return createUser(request.fullName(), request.email(), request.password(), "CANDIDATE");
    }

    /**
     * Creates a RECRUITER. NOT reachable from any URL: only the admin command
     * (AdminCommands, run on the server) calls this.
     */
    public User createRecruiter(String fullName, String email, String password) {
        return createUser(fullName, email, password, "RECRUITER");
    }

    /** One path for every new account, so sign-up and admin use the SAME checks and hashing. */
    private User createUser(String fullName, String email, String password, String role) {
        RegistrationRules.Clean clean = RegistrationRules.validate(fullName, email, password);

        if (userRepository.existsByEmailIgnoreCase(clean.email())) {
            throw ApiException.conflict("An account with this email already exists.");
        }

        User user = new User();
        user.setFullName(clean.fullName());
        user.setEmail(clean.email());
        user.setPasswordHash(passwordEncoder.encode(password));
        user.setRole(role);
        return userRepository.save(user);
    }

    /**
     * @param clientAddress the caller's network address, for the rate limit (from the connection,
     *                      never from a header the caller could fake)
     */
    public User login(String email, String password, String clientAddress) {
        String cleanEmail = email == null ? "" : email.trim();

        // Checked FIRST: while blocked, even the right password is refused, so guessing is pointless.
        long waitSeconds = rateLimiter.secondsUntilAllowed(cleanEmail, clientAddress);
        if (waitSeconds > 0) {
            log.warn("Login blocked by rate limit for {}s", waitSeconds);
            metrics.loginBlocked();
            throw new TooManyAttemptsException(waitSeconds);
        }

        Optional<User> found = cleanEmail.isEmpty()
                ? Optional.empty()
                : userRepository.findByEmailIgnoreCase(cleanEmail);

        String hash = found.map(User::getPasswordHash).orElse(dummyHash);
        boolean passwordOk = RegistrationRules.isComparable(password) && passwordEncoder.matches(password, hash);

        if (found.isEmpty() || !passwordOk) {
            // Same message for every failure: never say which part was wrong.
            // Logged WITHOUT the email: logs are read by many people and kept a long time.
            // A burst of these lines is the sign of password guessing.
            log.warn("Login failed");
            metrics.login(false);
            rateLimiter.recordFailure(cleanEmail, clientAddress);
            throw new ApiException(HttpStatus.UNAUTHORIZED, "Invalid email or password.");
        }
        log.info("Login succeeded for user {}", found.get().getId());
        metrics.login(true);
        rateLimiter.recordSuccess(cleanEmail, clientAddress);
        return found.get();
    }
}
