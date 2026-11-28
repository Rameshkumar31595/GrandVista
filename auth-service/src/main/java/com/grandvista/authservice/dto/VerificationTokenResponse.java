package com.grandvista.authservice.dto;

/** Returned after the code is correct. The token is shown once and must be sent with the registration. */
public record VerificationTokenResponse(String verificationToken, long expiresInSeconds) {
}
