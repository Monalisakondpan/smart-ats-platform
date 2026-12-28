package com.smartats.core_service.security;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jose.crypto.MACVerifier;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.text.ParseException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Date;
import java.util.Optional;

/**
 * Creates and checks the login token.
 * The token holds only the user id and an expiry time. Name and role are read from the database
 * on every request, so a removed or changed user takes effect immediately.
 */
@Service
public class JwtService {

    private static final Logger log = LoggerFactory.getLogger(JwtService.class);

    private final byte[] secret;
    private final long ttlMinutes;

    public JwtService(@Value("${app.auth.jwt-secret:}") String configuredSecret,
                      @Value("${app.auth.token-ttl-minutes:60}") long ttlMinutes) {
        if (configuredSecret == null || configuredSecret.isBlank()) {
            // Safe default: a random key. Nobody can guess it. Logins end when the server restarts.
            byte[] random = new byte[32];
            new SecureRandom().nextBytes(random);
            this.secret = random;
            log.warn("JWT_SECRET is not set. Using a random key: everyone is logged out when the server restarts.");
        } else {
            byte[] bytes = configuredSecret.getBytes(StandardCharsets.UTF_8);
            if (bytes.length < 32) {
                throw new IllegalStateException("JWT_SECRET must be at least 32 characters long.");
            }
            this.secret = bytes;
        }
        this.ttlMinutes = ttlMinutes;
    }

    /** Claim holding the user's session version: a password reset raises it, retiring older tokens. */
    static final String SESSION_VERSION = "sv";

    /** What a valid token says. */
    public record Token(int userId, int sessionVersion) {
    }

    public String issue(Integer userId) {
        return issue(userId, 0);
    }

    public String issue(Integer userId, int sessionVersion) {
        return issue(userId, sessionVersion, Instant.now());
    }

    // package-private so tests can create old (expired) tokens
    String issue(Integer userId, Instant now) {
        return issue(userId, 0, now);
    }

    String issue(Integer userId, int sessionVersion, Instant now) {
        try {
            JWTClaimsSet claims = new JWTClaimsSet.Builder()
                    .subject(String.valueOf(userId))
                    .claim(SESSION_VERSION, sessionVersion)
                    .issueTime(Date.from(now))
                    .expirationTime(Date.from(now.plus(ttlMinutes, ChronoUnit.MINUTES)))
                    .build();
            SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims);
            jwt.sign(new MACSigner(secret));
            return jwt.serialize();
        } catch (JOSEException e) {
            throw new IllegalStateException("Could not sign token", e);
        }
    }

    /** Returns the user id, or empty for ANY problem (bad format, wrong signature, expired). */
    public Optional<Integer> parseUserId(String token) {
        return parse(token).map(Token::userId);
    }

    Optional<Integer> parseUserId(String token, Instant now) {
        return parse(token, now).map(Token::userId);
    }

    /** The user id and session version, or empty for ANY problem (bad format, wrong signature, expired). */
    public Optional<Token> parse(String token) {
        return parse(token, Instant.now());
    }

    Optional<Token> parse(String token, Instant now) {
        try {
            SignedJWT jwt = SignedJWT.parse(token);
            if (!JWSAlgorithm.HS256.equals(jwt.getHeader().getAlgorithm())) {
                return Optional.empty();
            }
            if (!jwt.verify(new MACVerifier(secret))) {
                return Optional.empty();
            }
            JWTClaimsSet claims = jwt.getJWTClaimsSet();
            Date expires = claims.getExpirationTime();
            if (expires == null || !expires.toInstant().isAfter(now)) {
                return Optional.empty();
            }
            Long version = claims.getLongClaim(SESSION_VERSION); // null in tokens from before resets existed
            return Optional.of(new Token(Integer.parseInt(claims.getSubject()), version == null ? 0 : version.intValue()));
        } catch (ParseException | JOSEException | NumberFormatException e) {
            return Optional.empty();
        }
    }
}
