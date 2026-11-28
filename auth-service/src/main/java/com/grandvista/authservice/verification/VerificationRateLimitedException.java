package com.grandvista.authservice.verification;

import java.time.Duration;

public class VerificationRateLimitedException extends RuntimeException {
    private final Duration retryAfter;

    public VerificationRateLimitedException(String message, Duration retryAfter) {
        super(message);
        this.retryAfter = retryAfter;
    }

    public Duration retryAfter() {
        return retryAfter;
    }
}
