package com.grandvista.authservice.verification;

import java.time.Duration;

/** Sends the signup code. One small seam so the transport (SMTP, Gmail API, HTTP provider) can be swapped. */
public interface VerificationMailer {

    /** @return true if a mail transport and sender address are configured. */
    boolean isConfigured();

    /** @throws RuntimeException if the mail could not be handed to the mail server. Must never log the code. */
    void sendCode(String toEmail, String code, Duration validFor);

    /** Tells a person their account was deleted. Throws a RuntimeException if the mail could not be handed over. */
    void sendAccountDeleted(String toEmail);

    /** Sends the 6-digit code for a forgotten password. Throws a RuntimeException if the mail could not be handed over. Must never log the code. */
    void sendPasswordResetCode(String toEmail, String code, Duration validFor);
}
