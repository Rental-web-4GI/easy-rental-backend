package com.yowyob.easyrental.modules.onboarding.dto;

/**
 * Inscription d'un propriétaire : {@code POST /auth/owner/signup}
 * ({@code first_name}, {@code last_name}, {@code email}, {@code password}, {@code kind}).
 *
 * @param kind ORGANIZATION ou FREELANCE
 */
public record OwnerSignupRequest(String firstName, String lastName, String email, String password, String kind) {

    /** Jamais de mot de passe dans les journaux. */
    @Override
    public String toString() {
        return "OwnerSignupRequest[email=" + email + ", kind=" + kind + "]";
    }
}
