package com.smartats.core_service.security;

import com.smartats.core_service.observability.RequestIdFilter;
import com.smartats.core_service.repository.UserRepository;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;

/**
 * Runs on every request. If the login cookie is valid, it marks the request as "logged in as this user".
 * It never blocks a request itself. The rules in SecurityConfig decide who may do what.
 * NOT a @Component on purpose: it is created inside SecurityConfig, so it runs only once.
 */
public class JwtCookieFilter extends OncePerRequestFilter {

    private final JwtService jwtService;
    private final UserRepository userRepository;

    public JwtCookieFilter(JwtService jwtService, UserRepository userRepository) {
        this.jwtService = jwtService;
        this.userRepository = userRepository;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (SecurityContextHolder.getContext().getAuthentication() == null) {
            logInFromCookie(request);
        }
        chain.doFilter(request, response);
    }

    /**
     * Tries the cookies this request may use (AuthCookies.namesFor) in order; the first valid one wins.
     * A token is accepted only from the cookie its account's role belongs in, so a recruiter token
     * copied into the candidate cookie (or the other way round) is ignored.
     */
    private void logInFromCookie(HttpServletRequest request) {
        for (String name : AuthCookies.namesFor(request)) {
            String token = readCookie(request, name);
            if (token == null) {
                continue;
            }
            var parsed = jwtService.parse(token);
            // A token from before the user's last password reset carries an older session version.
            var found = parsed.flatMap(t -> userRepository.findById(t.userId()))
                    .filter(user -> user.getSessionVersion() == parsed.get().sessionVersion())
                    .filter(user -> AuthCookies.nameForRole(user.getRole()).equals(name));
            if (found.isPresent()) {
                var user = found.get();
                AuthUser principal = new AuthUser(user.getId(), user.getFullName(), user.getEmail(), user.getRole());
                SecurityContextHolder.getContext().setAuthentication(
                        new UsernamePasswordAuthenticationToken(
                                principal, null, List.of(new SimpleGrantedAuthority("ROLE_" + user.getRole()))));
                // Log lines for this request now say WHO made it (the id only, no personal data).
                MDC.put(RequestIdFilter.MDC_USER, String.valueOf(user.getId()));
                return;
            }
        }
    }

    private static String readCookie(HttpServletRequest request, String name) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null) {
            return null;
        }
        for (Cookie cookie : cookies) {
            if (name.equals(cookie.getName())) {
                return cookie.getValue();
            }
        }
        return null;
    }
}
