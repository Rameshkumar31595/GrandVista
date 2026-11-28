package com.grandvista.paymentservice.security;

/**
 * The Auth Service's answer about an account. {@code sessionVersion} is the version its tokens must carry
 * (claim "sv", missing = 0); a token with another version (password changed since) is refused.
 * A missing {@code sessionVersion} in the answer means the Auth Service is too old to answer: the request is
 * refused (fail closed), never let through.
 */
public record AccountStatus(boolean exists, boolean deleted, String role, Integer sessionVersion) {

    /** For tests and callers that do not care about sessions: version 0. */
    public AccountStatus(boolean exists, boolean deleted, String role) {
        this(exists, deleted, role, exists ? 0 : null);
    }

    public boolean active() {
        return exists && !deleted;
    }
}
