package com.smartats.core_service.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Set;

/**
 * Extra protection against CSRF (another website making your browser send a change request).
 * Every change (POST, PATCH, ...) must carry the header X-Requested-With.
 * A page on another website cannot add this header, because our CORS rules do not allow it.
 */
public class CsrfHeaderFilter extends OncePerRequestFilter {

    public static final String HEADER = "X-Requested-With";
    private static final Set<String> SAFE_METHODS = Set.of("GET", "HEAD", "OPTIONS", "TRACE");

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String value = request.getHeader(HEADER);
        boolean missing = value == null || value.isBlank();
        if (!SAFE_METHODS.contains(request.getMethod()) && missing) {
            JsonErrors.write(response, 403, "Missing required header " + HEADER + ".");
            return;
        }
        chain.doFilter(request, response);
    }
}
