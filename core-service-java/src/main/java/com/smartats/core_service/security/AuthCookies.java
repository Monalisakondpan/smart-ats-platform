package com.smartats.core_service.security;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;

import java.time.Duration;

/** Builds the login cookie. HttpOnly: JavaScript in the browser can never read it. */
@Component
public class AuthCookies {

    public static final String NAME = "ats_token";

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

    /** Value for the Set-Cookie header that logs the browser in. */
    public String create(String token) {
        return build(token, Duration.ofMinutes(ttlMinutes)).toString();
    }

    /** Value for the Set-Cookie header that logs the browser out. */
    public String clear() {
        return build("", Duration.ZERO).toString();
    }

    private ResponseCookie build(String value, Duration maxAge) {
        return ResponseCookie.from(NAME, value)
                .httpOnly(true)
                .secure(secure)
                .sameSite(sameSite)
                .path("/api")
                .maxAge(maxAge)
                .build();
    }
}
