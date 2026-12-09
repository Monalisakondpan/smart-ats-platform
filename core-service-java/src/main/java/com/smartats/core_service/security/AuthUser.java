package com.smartats.core_service.security;

/** The logged-in person for the current request. Built from the database on every request. */
public record AuthUser(Integer id, String fullName, String email, String role) {

    public boolean isRecruiter() {
        return "RECRUITER".equals(role);
    }

    public boolean isCandidate() {
        return "CANDIDATE".equals(role);
    }
}
