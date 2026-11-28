package com.grandvista.authservice.verification;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Duration;
import java.time.Instant;

/**
 * One row per e-mail address that is trying to sign up. Only digests are stored: never the code or the token.
 * Lives in its own table, so the users table and existing accounts are not touched.
 */
@Entity
@Table(name = "email_verifications")
public class EmailVerification {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, unique = true, length = 150)
    private String email;

    @Column(name = "code_hash", length = 64)
    private String codeHash;

    @Column(name = "code_expires_at")
    private Instant codeExpiresAt;

    @Column(name = "wrong_attempts", nullable = false)
    private int wrongAttempts;

    @Column(name = "last_sent_at")
    private Instant lastSentAt;

    /** Start of the current one-hour sending window and how many codes were sent in it. */
    @Column(name = "window_started_at")
    private Instant windowStartedAt;

    @Column(name = "sends_in_window", nullable = false)
    private int sendsInWindow;

    @Column(name = "token_hash", length = 64)
    private String tokenHash;

    @Column(name = "token_expires_at")
    private Instant tokenExpiresAt;

    protected EmailVerification() {
    }

    public EmailVerification(String email) {
        this.email = email;
    }

    /** @return seconds to wait if sending is not allowed now, else 0. Applies the cooldown and the hourly cap. */
    public long secondsUntilSendAllowed(Instant now, Duration cooldown, Duration window, int maxPerWindow) {
        if (lastSentAt != null && lastSentAt.plus(cooldown).isAfter(now)) {
            return Math.max(1, Duration.between(now, lastSentAt.plus(cooldown)).toSeconds());
        }
        if (windowStartedAt != null && windowStartedAt.plus(window).isAfter(now) && sendsInWindow >= maxPerWindow) {
            return Math.max(1, Duration.between(now, windowStartedAt.plus(window)).toSeconds());
        }
        return 0;
    }

    public void recordSend(Instant now, Duration window, String newCodeHash, Duration validFor) {
        if (windowStartedAt == null || !windowStartedAt.plus(window).isAfter(now)) {
            windowStartedAt = now;
            sendsInWindow = 0;
        }
        sendsInWindow++;
        lastSentAt = now;
        codeHash = newCodeHash;
        codeExpiresAt = now.plus(validFor);
        wrongAttempts = 0;
        tokenHash = null;
        tokenExpiresAt = null;
    }

    public boolean hasLiveCode(Instant now) {
        return codeHash != null && codeExpiresAt != null && codeExpiresAt.isAfter(now);
    }

    public int registerWrongAttempt() {
        return ++wrongAttempts;
    }

    public void invalidateCode() {
        codeHash = null;
        codeExpiresAt = null;
    }

    public void issueToken(String newTokenHash, Instant now, Duration validFor) {
        invalidateCode();
        tokenHash = newTokenHash;
        tokenExpiresAt = now.plus(validFor);
    }

    public boolean hasLiveToken(Instant now) {
        return tokenHash != null && tokenExpiresAt != null && tokenExpiresAt.isAfter(now);
    }

    public void consumeToken() {
        tokenHash = null;
        tokenExpiresAt = null;
    }

    public String getCodeHash() {
        return codeHash;
    }

    public String getTokenHash() {
        return tokenHash;
    }

    public int getWrongAttempts() {
        return wrongAttempts;
    }

    public String getEmail() {
        return email;
    }

    public Instant getLastSentAt() {
        return lastSentAt;
    }
}
