package com.smartats.core_service.security;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;

/**
 * Builds the login cookies. HttpOnly: JavaScript in the browser can never read them.
 *
 * <p>There is one cookie per kind of account, so a candidate logged in on the career portal and a
 * recruiter logged in on the dashboard can share one browser without logging each other out
 * (both sites call the same API, so a single cookie would always hold the last login).
 * Each site says which cookie it means with the {@value #APP_HEADER} header.
 */
@Component
public class AuthCookies {

    public static final String CANDIDATE = "ats_candidate";
    public static final String RECRUITER = "ats_recruiter";
    /** Sent by the frontends: {@code candidate} (career portal) or {@code recruiter} (dashboard). */
    public static final String APP_HEADER = "X-ATS-App";

    private final boolean secure;
    private final String sameSite;
    private final long ttlMinutes;

    public AuthCookies(@Value("${app.auth.cookie-secure:false}") boolean secure,
                       @Value("${app.auth.cookie-same-site:Lax}") String sameSite,
                       @Value("${app.auth.token-ttl-minutes:60}") long ttlMinutes) {
        this.secure = secure;
        this.sameSite = sameSite;
        this.ttlMinutes = ttlMinutes;
    }

    /** The cookie an account of this role logs in with. */
    public static String nameForRole(String role) {
        return "CANDIDATE".equals(role) ? CANDIDATE : RECRUITER;
    }

    /**
     * The cookies this request may log in with, in order. A site that names itself gets only its
     * own cookie. A request that does not (a plain link such as "Open resume", Swagger, curl) gets
     * the recruiter cookie first, because every such link in the product is on the dashboard.
     */
    public static List<String> namesFor(HttpServletRequest request) {
        String app = request.getHeader(APP_HEADER);
        if ("candidate".equalsIgnoreCase(app)) {
            return List.of(CANDIDATE);
        }
        if ("recruiter".equalsIgnoreCase(app)) {
            return List.of(RECRUITER);
        }
        return List.of(RECRUITER, CANDIDATE);
    }

    /** The role the calling site is for, or null when the request does not say. */
    public static String expectedRole(HttpServletRequest request) {
        String app = request.getHeader(APP_HEADER);
        if ("candidate".equalsIgnoreCase(app)) {
            return "CANDIDATE";
        }
        if ("recruiter".equalsIgnoreCase(app)) {
            return "RECRUITER";
        }
        return null;
    }

    /** Value for the Set-Cookie header that logs an account of this role in. */
    public String create(String token, String role) {
        return build(nameForRole(role), token, Duration.ofMinutes(ttlMinutes)).toString();
    }

    /** Value for the Set-Cookie header that removes the named login cookie. */
    public String clear(String name) {
        return build(name, "", Duration.ZERO).toString();
    }

    private ResponseCookie build(String name, String value, Duration maxAge) {
        return ResponseCookie.from(name, value)
                .httpOnly(true)
                .secure(secure)
                .sameSite(sameSite)
                .path("/api")
                .maxAge(maxAge)
                .build();
    }
}
