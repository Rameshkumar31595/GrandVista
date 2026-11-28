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
 * One row per e-mail address of an existing account that asked for a password reset code. Only a digest of the code
 * is stored, never the code itself. Own table: the users table and the sign-up verification table are not touched.
 */
@Entity
@Table(name = "password_resets")
public class PasswordReset {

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

    @Column(name = "window_started_at")
    private Instant windowStartedAt;

    @Column(name = "sends_in_window", nullable = false)
    private int sendsInWindow;

    protected PasswordReset() {
    }

    public PasswordReset(String email) {
        this.email = email;
    }

    /** @return seconds to wait if sending is not allowed now, else 0 (cooldown between codes and a cap per window). */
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
    }

    public boolean hasLiveCode(Instant now) {
        return codeHash != null && codeExpiresAt != null && codeExpiresAt.isAfter(now);
    }

    public int registerWrongAttempt() {
        return ++wrongAttempts;
    }

    /** Single use: after a correct code or too many wrong ones the code is gone. */
    public void invalidateCode() {
        codeHash = null;
        codeExpiresAt = null;
    }

    public String getCodeHash() {
        return codeHash;
    }

    public int getWrongAttempts() {
        return wrongAttempts;
    }

    public String getEmail() {
        return email;
    }
}
