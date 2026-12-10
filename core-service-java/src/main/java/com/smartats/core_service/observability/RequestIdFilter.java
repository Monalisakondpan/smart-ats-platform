package com.smartats.core_service.observability;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Gives every request an ID and writes one log line per request.
 *
 * <p>The ID goes into the MDC (a per-request map the logger reads), so EVERY log line written while
 * handling this request carries it, without passing it around by hand. It is also returned in the
 * X-Request-ID response header (so a user or the UI can report it) and attached to RabbitMQ messages
 * (so Python's log lines carry the same ID).
 *
 * <p>Runs first, before the security filters, so even refused requests (401/403) get an ID.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class RequestIdFilter extends OncePerRequestFilter {

    public static final String HEADER = "X-Request-ID";
    public static final String MDC_KEY = "requestId";
    /** Set by JwtCookieFilter once the login cookie is checked. */
    public static final String MDC_USER = "userId";

    private static final Logger log = LoggerFactory.getLogger(RequestIdFilter.class);
    // An ID sent by a caller is reused only if it looks safe: it ends up in logs, and a value with
    // line breaks or JSON characters could forge fake log lines ("log injection").
    private static final Pattern SAFE_ID = Pattern.compile("[A-Za-z0-9-]{8,64}");
    private static final int MAX_LOGGED = 512;

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String incoming = request.getHeader(HEADER);
        String requestId = incoming != null && SAFE_ID.matcher(incoming).matches()
                ? incoming
                : UUID.randomUUID().toString();

        MDC.put(MDC_KEY, requestId);
        response.setHeader(HEADER, requestId);
        long start = System.nanoTime();
        try {
            chain.doFilter(request, response);
        } finally {
            long durationMs = (System.nanoTime() - start) / 1_000_000;
            String method = forLog(request.getMethod());
            String path = forLog(request.getRequestURI());
            log.atInfo()
                    .addKeyValue("method", method)
                    .addKeyValue("path", path)
                    .addKeyValue("status", response.getStatus())
                    .addKeyValue("durationMs", durationMs)
                    .log("{} {} -> {} in {} ms", method, path, response.getStatus(), durationMs);
            // Threads are reused for the next request: never leave this request's IDs behind.
            MDC.remove(MDC_KEY);
            MDC.remove(MDC_USER);
        }
    }

    /** The caller controls the path: line breaks or control characters could forge fake log lines. */
    static String forLog(String value) {
        if (value == null) {
            return "";
        }
        String cut = value.length() > MAX_LOGGED ? value.substring(0, MAX_LOGGED) + "..." : value;
        // Allow-list: only characters a URL path and an HTTP method normally contain survive; anything
        // else (line breaks, control characters, spaces, quotes) becomes "_". Done last, so the value
        // that reaches the log is exactly this result (the form CodeQL recognises as a sanitiser).
        return cut.replaceAll("[^A-Za-z0-9/._~%:?&=+@!$*,;-]", "_");
    }

    /** Health checks run every few seconds; logging each one would bury the real traffic. */
    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return request.getRequestURI().startsWith("/actuator");
    }
}
