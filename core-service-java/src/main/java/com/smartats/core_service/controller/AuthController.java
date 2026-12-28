package com.smartats.core_service.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import com.smartats.core_service.dto.DeleteAccountRequest;
import com.smartats.core_service.dto.ForgotPasswordRequest;
import com.smartats.core_service.dto.LoginRequest;
import com.smartats.core_service.dto.RegisterRequest;
import com.smartats.core_service.dto.ResetPasswordRequest;
import com.smartats.core_service.dto.UserResponse;
import com.smartats.core_service.exception.ApiException;
import com.smartats.core_service.model.User;
import com.smartats.core_service.security.AuthCookies;
import com.smartats.core_service.security.AuthUser;
import com.smartats.core_service.security.JwtService;
import com.smartats.core_service.service.AccountDeletionService;
import com.smartats.core_service.service.AuthService;
import com.smartats.core_service.service.PasswordResetService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@Tag(name = "Auth", description = "Sign-up, login and the current user")
@RequestMapping("/api/auth")
public class AuthController {

    private final AuthService authService;
    private final JwtService jwtService;
    private final AuthCookies authCookies;
    private final AccountDeletionService accountDeletion;
    private final PasswordResetService passwordReset;

    public AuthController(AuthService authService, JwtService jwtService, AuthCookies authCookies,
                          AccountDeletionService accountDeletion, PasswordResetService passwordReset) {
        this.authService = authService;
        this.jwtService = jwtService;
        this.authCookies = authCookies;
        this.accountDeletion = accountDeletion;
        this.passwordReset = passwordReset;
    }

    @Operation(summary = "Create a candidate account", description = "Public sign-up always creates a CANDIDATE. Recruiters are created with the server command `create-recruiter`.")
    @PostMapping("/register")
    public ResponseEntity<UserResponse> register(@RequestBody RegisterRequest request) {
        User user = authService.register(request);
        return loggedIn(HttpStatus.CREATED, user);
    }

    @Operation(summary = "Log in", description = "Sets the HttpOnly login cookie. After 5 wrong passwords for an account (or 20 from one address) in 15 minutes, answers 429 with Retry-After.")
    @PostMapping("/login")
    public ResponseEntity<UserResponse> login(@RequestBody LoginRequest request, HttpServletRequest http) {
        if (request == null) {
            throw ApiException.badRequest("Request body is required.");
        }
        // The address of the network connection, NOT the X-Forwarded-For header: anyone can fake
        // that header and send a new "address" with every guess. Behind a real load balancer, set
        // server.forward-headers-strategy so Spring takes it only from that trusted proxy.
        User user = authService.login(request.email(), request.password(), http.getRemoteAddr());
        // Each site logs in only its own kind of account, so a candidate on the dashboard (or a
        // recruiter on the portal) is told where to go and gets no cookie at all.
        String expected = AuthCookies.expectedRole(http);
        if (expected != null && !expected.equals(user.getRole())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "CANDIDATE".equals(user.getRole())
                    ? "This is the recruiter login. Candidates, please log in on the Candidate Career Portal."
                    : "This is the candidate portal. Recruiters, please log in on the Recruiter Dashboard.");
        }
        return loggedIn(HttpStatus.OK, user);
    }

    @Operation(summary = "Log out", description = "Clears the calling site's login cookie (X-ATS-App), or both when the request does not say which site it is.")
    @PostMapping("/logout")
    public ResponseEntity<Void> logout(HttpServletRequest http) {
        String[] cleared = AuthCookies.namesFor(http).stream().map(authCookies::clear).toArray(String[]::new);
        return ResponseEntity.noContent()
                .header(HttpHeaders.SET_COOKIE, cleared)
                .build();
    }

    @Operation(summary = "Delete my account and data",
            description = "Candidates only. Asks for the password again (same rate limit as login). Permanently "
                    + "deletes the account, every application, the AI analyses and search passages made from them, "
                    + "pending emails and the resume files, then clears the login cookie. Cannot be undone.")
    @PostMapping("/delete-account")
    public ResponseEntity<Void> deleteAccount(@AuthenticationPrincipal AuthUser user,
                                              @RequestBody(required = false) DeleteAccountRequest request,
                                              HttpServletRequest http) {
        if (request == null || request.password() == null || request.password().isEmpty()) {
            throw ApiException.badRequest("Enter your password to confirm.");
        }
        accountDeletion.deleteOwnAccount(user, request.password(), http.getRemoteAddr());
        return ResponseEntity.noContent()
                .header(HttpHeaders.SET_COOKIE, authCookies.clear(AuthCookies.CANDIDATE))
                .build();
    }

    @Operation(summary = "Ask for a password reset link",
            description = "Always answers 202 with the same message, whether or not the email has an account. "
                    + "If it does, a link that works once is emailed (at most 3 per account per 15 minutes).")
    @PostMapping("/forgot-password")
    public ResponseEntity<Map<String, String>> forgotPassword(@RequestBody(required = false) ForgotPasswordRequest request) {
        passwordReset.requestReset(request == null ? null : request.email());
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(Map.of("message",
                "If an account exists for that email, we have sent a link to reset the password. It works once, for "
                        + passwordReset.ttlMinutes() + " minutes."));
    }

    @Operation(summary = "Set a new password with a reset link",
            description = "Takes the secret from the link and the new password (same rules as sign-up). "
                    + "Logs out every existing session of the account. Does not log in.")
    @PostMapping("/reset-password")
    public ResponseEntity<Void> resetPassword(@RequestBody(required = false) ResetPasswordRequest request) {
        if (request == null) {
            throw ApiException.badRequest("Request body is required.");
        }
        passwordReset.resetPassword(request.token(), request.password());
        return ResponseEntity.noContent().build();
    }

    @Operation(summary = "Who am I", description = "The logged-in user, or 401.")
    @GetMapping("/me")
    public UserResponse me(@AuthenticationPrincipal AuthUser user) {
        return new UserResponse(user.id(), user.fullName(), user.email(), user.role());
    }

    private ResponseEntity<UserResponse> loggedIn(HttpStatus status, User user) {
        String token = jwtService.issue(user.getId(), user.getSessionVersion());
        return ResponseEntity.status(status)
                .header(HttpHeaders.SET_COOKIE, authCookies.create(token, user.getRole()))
                .body(UserResponse.from(user));
    }
}
