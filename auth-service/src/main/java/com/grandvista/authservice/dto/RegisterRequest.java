package com.grandvista.authservice.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * Public registration payload. There is deliberately NO role field:
 * every self-registered account becomes ROLE_USER.
 */
public record RegisterRequest(

        @NotBlank(message = "Name is required")
        @Size(min = 2, max = 100, message = "Name must be between 2 and 100 characters")
        String name,

        @NotBlank(message = "Email is required")
        @Email(message = "Email must be a valid email address")
        @Size(max = 150, message = "Email must be at most 150 characters")
        String email,

        @NotBlank(message = "Password is required")
        // BCrypt only uses the first 72 bytes, so longer passwords are rejected.
        @Size(min = 8, max = 72, message = "Password must be between 8 and 72 characters")
        @Pattern(regexp = "^(?=.*[A-Za-z])(?=.*\\d).+$",
                message = "Password must contain at least one letter and one digit")
        String password,

        /** Proof of e-mail ownership from /auth/register/verify-code. Required only when verification is switched on. */
        @Size(max = 100, message = "Verification token is too long")
        String verificationToken
) {
    /** Keeps existing callers (and tests) that register without a token compiling. */
    public RegisterRequest(String name, String email, String password) {
        this(name, email, password, null);
    }
}
