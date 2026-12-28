package com.smartats.core_service.config;

import com.smartats.core_service.observability.AtsMetrics;
import com.smartats.core_service.repository.UserRepository;
import com.smartats.core_service.security.BulkheadPasswordEncoder;
import com.smartats.core_service.security.CsrfHeaderFilter;
import com.smartats.core_service.security.JsonErrors;
import com.smartats.core_service.security.AuthCookies;
import com.smartats.core_service.security.JwtCookieFilter;
import com.smartats.core_service.security.JwtService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.header.writers.CrossOriginResourcePolicyHeaderWriter;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import java.util.List;

/**
 * Who may call what. Rules are checked top to bottom; the first match wins.
 * Least privilege: anything not listed needs a login.
 */
@Configuration
@EnableWebSecurity
public class SecurityConfig {

    /**
     * bcrypt (cost 10, about 60 ms of CPU per hash) inside a bulkhead: at most maxConcurrent
     * hashes at once, so a flood of sign-ups or logins cannot take every core. Extra requests get
     * 503 "busy, try again" (see BulkheadPasswordEncoder and docs/performance.md).
     * 0 means "a quarter of the CPU cores, at least 1": measured, half was still too many, since
     * the cores Java sees are often hyperthreads shared with Postgres (docs/performance.md).
     */
    @Bean
    public PasswordEncoder passwordEncoder(
            @Value("${app.auth.hashing.max-concurrent:0}") int maxConcurrent,
            @Value("${app.auth.hashing.max-wait-ms:100}") long maxWaitMillis,
            AtsMetrics metrics) {
        int limit = maxConcurrent > 0 ? maxConcurrent
                : Math.max(1, Runtime.getRuntime().availableProcessors() / 4);
        return new BulkheadPasswordEncoder(new BCryptPasswordEncoder(10), limit, maxWaitMillis,
                metrics::hashingTurnedAway);
    }

    // We log in through /api/auth/login, not Spring's own login.
    // This bean stops Spring from creating a random default user with a password in the log.
    @Bean
    public UserDetailsService noDefaultUser() {
        return username -> {
            throw new UsernameNotFoundException("Not used");
        };
    }

    // Only our own frontends may call the API from a browser, and they may send the login cookie.
    @Bean
    public CorsConfigurationSource corsConfigurationSource(@Value("${app.cors.allowed-origins}") String[] origins) {
        CorsConfiguration config = new CorsConfiguration();
        config.setAllowedOrigins(List.of(origins));
        config.setAllowedMethods(List.of("GET", "POST", "PATCH", "OPTIONS"));
        config.setAllowedHeaders(List.of("Content-Type", "X-Requested-With", AuthCookies.APP_HEADER));
        config.setAllowCredentials(true);
        config.setMaxAge(3600L);
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/api/**", config);
        return source;
    }

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http,
                                                   JwtService jwtService,
                                                   UserRepository userRepository) throws Exception {
        http
                // CSRF is handled by SameSite cookies + the X-Requested-With header (CsrfHeaderFilter)
                .csrf(csrf -> csrf.disable())
                .cors(Customizer.withDefaults())
                // Spring's default headers (nosniff, DENY framing, no caching) plus Cross-Origin-Resource-Policy:
                // no other page may embed API answers (found by the OWASP ZAP scan). Our sites call the API
                // with CORS requests, which this header does not affect.
                .headers(headers -> headers.crossOriginResourcePolicy(corp -> corp.policy(
                        CrossOriginResourcePolicyHeaderWriter.CrossOriginResourcePolicy.SAME_ORIGIN)))
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.OPTIONS, "/**").permitAll()
                        // anyone
                        .requestMatchers(HttpMethod.POST, "/api/auth/login", "/api/auth/register", "/api/auth/logout",
                                "/api/auth/forgot-password", "/api/auth/reset-password").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/jobs").permitAll()
                        // API documentation (lists endpoints only; each endpoint still checks the login)
                        .requestMatchers(HttpMethod.GET, "/api/docs", "/api/docs/**", "/api/openapi",
                                "/api/openapi/**", "/swagger-ui/**", "/api/swagger-ui/**").permitAll()
                        // health checks and metrics: served only on the internal management port (8081),
                        // which docker-compose never publishes. Only Docker and Prometheus reach it.
                        .requestMatchers(HttpMethod.GET, "/actuator/health", "/actuator/health/**",
                                "/actuator/prometheus").permitAll()
                        // recruiters only (the service also checks they OWN the job)
                        .requestMatchers(HttpMethod.GET, "/api/jobs/mine").hasRole("RECRUITER")
                        .requestMatchers(HttpMethod.POST, "/api/jobs").hasRole("RECRUITER")
                        .requestMatchers(HttpMethod.PATCH, "/api/jobs/**").hasRole("RECRUITER")
                        .requestMatchers(HttpMethod.GET, "/api/applications/job/**").hasRole("RECRUITER")
                        .requestMatchers(HttpMethod.GET, "/api/applications/*/ai-analysis").hasRole("RECRUITER")
                        .requestMatchers(HttpMethod.GET, "/api/search/**").hasRole("RECRUITER")
                        .requestMatchers(HttpMethod.POST, "/api/assistant/**").hasRole("RECRUITER")
                        .requestMatchers("/api/suggestions/**", "/api/suggestions").hasRole("RECRUITER")
                        .requestMatchers(HttpMethod.PATCH, "/api/applications/**").hasRole("RECRUITER")
                        // candidates only
                        .requestMatchers(HttpMethod.POST, "/api/applications").hasRole("CANDIDATE")
                        .requestMatchers(HttpMethod.POST, "/api/auth/delete-account").hasRole("CANDIDATE")
                        .requestMatchers(HttpMethod.GET, "/api/applications/mine").hasRole("CANDIDATE")
                        // everything else (/api/auth/me, resume download) needs a login;
                        // the service checks the person owns that application
                        .anyRequest().authenticated())
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint((request, response, ex) ->
                                JsonErrors.write(response, 401, "Please log in."))
                        .accessDeniedHandler((request, response, ex) ->
                                JsonErrors.write(response, 403, "You do not have permission to do this.")))
                .addFilterBefore(new CsrfHeaderFilter(), UsernamePasswordAuthenticationFilter.class)
                .addFilterBefore(new JwtCookieFilter(jwtService, userRepository), UsernamePasswordAuthenticationFilter.class);

        return http.build();
    }
}
