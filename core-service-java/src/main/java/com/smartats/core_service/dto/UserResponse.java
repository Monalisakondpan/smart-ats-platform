package com.smartats.core_service.dto;

import com.smartats.core_service.model.User;

/** What the browser learns about the logged-in user. Never includes the password hash. */
public record UserResponse(Integer id, String fullName, String email, String role) {

    public static UserResponse from(User user) {
        return new UserResponse(user.getId(), user.getFullName(), user.getEmail(), user.getRole());
    }
}
