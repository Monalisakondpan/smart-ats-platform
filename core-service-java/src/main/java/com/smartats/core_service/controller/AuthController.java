package com.smartats.core_service.controller;

import com.smartats.core_service.dto.LoginRequest;
import com.smartats.core_service.dto.RegisterRequest;
import com.smartats.core_service.dto.UserResponse;
import com.smartats.core_service.exception.ApiException;
import com.smartats.core_service.model.User;
import com.smartats.core_service.security.AuthCookies;
import com.smartats.core_service.security.AuthUser;
import com.smartats.core_service.security.JwtService;
import com.smartats.core_service.service.AuthService;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private final AuthService authService;
    private final JwtService jwtService;
    private final AuthCookies authCookies;

    public AuthController(AuthService authService, JwtService jwtService, AuthCookies authCookies) {
        this.authService = authService;
        this.jwtService = jwtService;
        this.authCookies = authCookies;
    }

    @PostMapping("/register")
    public ResponseEntity<UserResponse> register(@RequestBody RegisterRequest request) {
        User user = authService.register(request);
        return loggedIn(HttpStatus.CREATED, user);
    }

    @PostMapping("/login")
    public ResponseEntity<UserResponse> login(@RequestBody LoginRequest request) {
        if (request == null) {
            throw ApiException.badRequest("Request body is required.");
        }
        User user = authService.login(request.email(), request.password());
        return loggedIn(HttpStatus.OK, user);
    }

    @PostMapping("/logout")
    public ResponseEntity<Void> logout() {
        return ResponseEntity.noContent()
                .header(HttpHeaders.SET_COOKIE, authCookies.clear())
                .build();
    }

    @GetMapping("/me")
    public UserResponse me(@AuthenticationPrincipal AuthUser user) {
        return new UserResponse(user.id(), user.fullName(), user.email(), user.role());
    }

    private ResponseEntity<UserResponse> loggedIn(HttpStatus status, User user) {
        String token = jwtService.issue(user.getId());
        return ResponseEntity.status(status)
                .header(HttpHeaders.SET_COOKIE, authCookies.create(token))
                .body(UserResponse.from(user));
    }
}
