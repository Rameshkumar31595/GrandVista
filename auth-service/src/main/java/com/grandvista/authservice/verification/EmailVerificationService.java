package com.grandvista.authservice.verification;

import com.grandvista.authservice.config.JwtProperties;
import com.grandvista.authservice.dto.CodeSentResponse;
import com.grandvista.authservice.dto.VerificationTokenResponse;
import com.grandvista.authservice.exception.DuplicateEmailException;
import com.grandvista.authservice.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Base64;
import java.util.Deque;
import java.util.HexFormat;

/**
 * E-mail ownership check before registration: send code, verify code (returns a single-use token), register with token.
 * <ul>
 *   <li>The 6-digit code and the token are stored only as HMAC-SHA256 digests (server secret). Never logged.</li>
 *   <li>Limits (checked under a row lock): 1 code per cooldown, N per hour per address, a wrong-code limit that kills
 *       the code, and a cap on all sends together to protect the mail quota. The last cap is in memory (one instance).</li>
 *   <li>A transient mail failure affects only "send code". It never touches login or existing accounts.</li>
 * </ul>
 */
@Service
public class EmailVerificationService {

    private static final Logger log = LoggerFactory.getLogger(EmailVerificationService.class);
    private static final SecureRandom RANDOM = new SecureRandom();

    private final EmailVerificationRepository repository;
    private final UserRepository userRepository;
    private final VerificationMailer mailer;
    private final EmailVerificationProperties props;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final byte[] hmacKey;
    private final Deque<Instant> allSends = new ArrayDeque<>();

    @Autowired
    public EmailVerificationService(EmailVerificationRepository repository, UserRepository userRepository,
                                    VerificationMailer mailer, EmailVerificationProperties props,
                                    TransactionTemplate tx, JwtProperties jwt) {
        this(repository, userRepository, mailer, props, tx, Clock.systemUTC(), jwt);
    }

    EmailVerificationService(EmailVerificationRepository repository, UserRepository userRepository,
                             VerificationMailer mailer, EmailVerificationProperties props,
                             TransactionTemplate tx, Clock clock, JwtProperties jwt) {
        this.repository = repository;
        this.userRepository = userRepository;
        this.mailer = mailer;
        this.props = props;
        this.tx = tx;
        this.clock = clock;
        this.hmacKey = ("grandvista-email-verification:" + jwt.secret()).getBytes(StandardCharsets.UTF_8);
    }

    public boolean isRequired() {
        return props.required();
    }

    /** Verification is on and the mail setup works (what the sign-up page needs to know). */
    public boolean isAvailable() {
        return props.required() && mailer.isConfigured();
    }

    public CodeSentResponse sendCode(String rawEmail) {
        requireAvailable();
        String email = normalize(rawEmail);
        if (userRepository.existsByEmail(email)) {
            throw new DuplicateEmailException(email);
        }
        Instant now = clock.instant();
        String code = String.format("%06d", RANDOM.nextInt(1_000_000));
        // Step 1 (short transaction): check limits and store the digest. The mail is sent after it commits.
        tx.executeWithoutResult(status -> {
            EmailVerification v = lockOrCreate(email);
            long wait = v.secondsUntilSendAllowed(now, props.resendCooldown(), props.sendWindow(),
                    props.maxSendsPerWindow());
            if (wait > 0) {
                throw new VerificationRateLimitedException(
                        "Please wait before asking for another code", Duration.ofSeconds(wait));
            }
            reserveGlobalSlot(now);
            v.recordSend(now, props.sendWindow(), digest(email, code), props.codeValidity());
            repository.saveAndFlush(v);
        });
        try {
            mailer.sendCode(email, code, props.codeValidity());
        } catch (RuntimeException ex) {
            // The code stays stored but unused; the guest can retry after the cooldown. The code is never logged.
            log.warn("Verification e-mail could not be sent for {} ({})", mask(email), ex.getClass().getSimpleName());
            throw new VerificationUnavailableException("We could not send the verification email. Please try again shortly.");
        }
        log.info("Verification code sent to {}", mask(email));
        return new CodeSentResponse("Verification code sent", props.codeValidity().toSeconds(),
                props.resendCooldown().toSeconds());
    }

    public VerificationTokenResponse verifyCode(String rawEmail, String code) {
        requireAvailable();
        String email = normalize(rawEmail);
        Instant now = clock.instant();
        String token = newToken();
        VerificationTokenResponse response = tx.execute(status -> {
            EmailVerification v = repository.findByEmailForUpdate(email).orElse(null);
            if (v == null || !v.hasLiveCode(now)) {
                throw new InvalidVerificationException("The code is wrong or has expired. Please request a new code.");
            }
            if (!constantTimeEquals(v.getCodeHash(), digest(email, code))) {
                if (v.registerWrongAttempt() >= props.maxWrongAttempts()) {
                    v.invalidateCode();
                }
                repository.saveAndFlush(v);
                // A wrong attempt must persist, so the exception is raised after the commit (see below).
                return null;
            }
            v.issueToken(digest(email, token), now, props.tokenValidity());
            repository.saveAndFlush(v);
            return new VerificationTokenResponse(token, props.tokenValidity().toSeconds());
        });
        if (response == null) {
            throw new InvalidVerificationException("The code is wrong or has expired. Please request a new code.");
        }
        return response;
    }

    /**
     * Called by registration. When verification is off this does nothing (legacy behaviour). When it is on, a valid
     * single-use token for this exact address is mandatory; it is consumed here, inside the registration transaction.
     */
    public void requireValidTokenAndConsume(String rawEmail, String token) {
        if (!props.required()) {
            return;
        }
        String email = normalize(rawEmail);
        Instant now = clock.instant();
        EmailVerification v = token == null || token.isBlank() ? null
                : repository.findByEmailForUpdate(email).orElse(null);
        if (v == null || !v.hasLiveToken(now) || !constantTimeEquals(v.getTokenHash(), digest(email, token))) {
            throw new InvalidVerificationException("Email verification is required. Please verify your email first.");
        }
        v.consumeToken();
        repository.saveAndFlush(v);
    }

    // ------------------------------------------------------------------ helpers

    private void requireAvailable() {
        if (!props.required()) {
            throw new VerificationUnavailableException("Email verification is not enabled");
        }
        if (!mailer.isConfigured()) {
            throw new VerificationUnavailableException("Email verification is temporarily unavailable");
        }
    }

    private EmailVerification lockOrCreate(String email) {
        var existing = repository.findByEmailForUpdate(email);
        if (existing.isPresent()) {
            return existing.get();
        }
        try {
            return repository.saveAndFlush(new EmailVerification(email));
        } catch (DataIntegrityViolationException ex) {
            throw new VerificationRateLimitedException("Please try again in a moment", Duration.ofSeconds(5));
        }
    }

    private synchronized void reserveGlobalSlot(Instant now) {
        Instant cutoff = now.minus(props.sendWindow());
        while (!allSends.isEmpty() && allSends.peekFirst().isBefore(cutoff)) {
            allSends.pollFirst();
        }
        if (allSends.size() >= props.maxSendsPerWindowAllAddresses()) {
            throw new VerificationRateLimitedException("Too many verification emails right now. Please try again later",
                    Duration.ofMinutes(5));
        }
        allSends.addLast(now);
    }

    String digest(String email, String secret) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(hmacKey, "HmacSHA256"));
            mac.update(email.getBytes(StandardCharsets.UTF_8));
            mac.update((byte) 0);
            return HexFormat.of().formatHex(mac.doFinal(secret.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception ex) {
            throw new IllegalStateException("HMAC unavailable", ex);
        }
    }

    private static boolean constantTimeEquals(String a, String b) {
        return a != null && b != null
                && MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
    }

    private static String newToken() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String normalize(String email) {
        return email.trim().toLowerCase();
    }

    static String mask(String email) {
        int at = email.indexOf('@');
        return at <= 1 ? "***" : email.charAt(0) + "***" + email.substring(at);
    }
}
