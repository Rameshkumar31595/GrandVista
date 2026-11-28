package com.grandvista.authservice.verification;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;

/**
 * Signup e-mail verification, bound from {@code grandvista.registration.email-verification.*}.
 * OFF by default: registration behaves exactly as before. When {@code required=true} the server refuses
 * /auth/register without a valid verification token (fail closed, also when the mail setup is broken).
 */
@ConfigurationProperties(prefix = "grandvista.registration.email-verification")
public record EmailVerificationProperties(
        boolean required,
        @DefaultValue("") String from,
        @DefaultValue("PT10M") Duration codeValidity,
        @DefaultValue("PT30M") Duration tokenValidity,
        @DefaultValue("PT1M") Duration resendCooldown,
        @DefaultValue("PT1H") Duration sendWindow,
        @DefaultValue("5") int maxSendsPerWindow,
        @DefaultValue("5") int maxWrongAttempts,
        @DefaultValue("60") int maxSendsPerWindowAllAddresses) {
}
