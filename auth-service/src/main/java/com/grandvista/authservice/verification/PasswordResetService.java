package com.grandvista.authservice.verification;

import com.grandvista.authservice.config.JwtProperties;
import com.grandvista.authservice.demo.DemoAccount;
import com.grandvista.authservice.dto.CodeSentResponse;
import com.grandvista.authservice.entity.User;
import com.grandvista.authservice.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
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
import java.util.Deque;
import java.util.HexFormat;
import java.util.Optional;

/**
 * Forgotten password: e-mail a 6-digit code, then set a new password with that code.
 * <ul>
 *   <li>"Forgot" always answers the same way, whether or not the address has an account, so the page cannot be used
 *       to find out who is registered. A code is only e-mailed to a real, active (not being deleted) account.</li>
 *   <li>The code is stored only as an HMAC-SHA256 digest (own key, different from the sign-up one) and never logged.</li>
 *   <li>Limits reuse the sign-up settings: one code per cooldown, N per window per address, a wrong-code limit that
 *       kills the code, and a cap on all sends together. Checked under a row lock.</li>
 *   <li>The code works once. The new password is saved in the same transaction that uses the code up.</li>
 *   <li>Nothing here touches login: a mail failure only affects "send code".</li>
 * </ul>
 */
@Service
public class PasswordResetService {

    private static final Logger log = LoggerFactory.getLogger(PasswordResetService.class);
    private static final SecureRandom RANDOM = new SecureRandom();
    static final String INVALID_CODE_MESSAGE = "The code is wrong or has expired. Please request a new code.";

    private final PasswordResetRepository repository;
    private final UserRepository userRepository;
    private final VerificationMailer mailer;
    private final EmailVerificationProperties props;
    private final TransactionTemplate tx;
    private final PasswordEncoder passwordEncoder;
    private final Clock clock;
    private final byte[] hmacKey;
    private final Deque<Instant> allSends = new ArrayDeque<>();

    @Autowired
    public PasswordResetService(PasswordResetRepository repository, UserRepository userRepository,
                                VerificationMailer mailer, EmailVerificationProperties props,
                                TransactionTemplate tx, PasswordEncoder passwordEncoder, JwtProperties jwt) {
        this(repository, userRepository, mailer, props, tx, passwordEncoder, Clock.systemUTC(), jwt);
    }

    PasswordResetService(PasswordResetRepository repository, UserRepository userRepository,
                         VerificationMailer mailer, EmailVerificationProperties props, TransactionTemplate tx,
                         PasswordEncoder passwordEncoder, Clock clock, JwtProperties jwt) {
        this.repository = repository;
        this.userRepository = userRepository;
        this.mailer = mailer;
        this.props = props;
        this.tx = tx;
        this.passwordEncoder = passwordEncoder;
        this.clock = clock;
        this.hmacKey = ("grandvista-password-reset:" + jwt.secret()).getBytes(StandardCharsets.UTF_8);
    }

    /**
     * Step 1. Same answer for every well-formed address. The only differing outcome is "feature off / mail not set
     * up" (503), which does not depend on the address.
     */
    public CodeSentResponse requestCode(String rawEmail) {
        requireAvailable();
        String email = normalize(rawEmail);
        CodeSentResponse generic = new CodeSentResponse(
                "If an account exists for this email, a reset code has been sent",
                props.codeValidity().toSeconds(), props.resendCooldown().toSeconds());

        Optional<User> user = userRepository.findByEmail(email);
        if (user.isEmpty() || user.get().isDeleted() || email.endsWith("@" + DemoAccount.DOMAIN)) {
            log.info("Password reset requested for an address with no active account ({})", mask(email));
            return generic;
        }

        Instant now = clock.instant();
        String code = String.format("%06d", RANDOM.nextInt(1_000_000));
        Boolean reserved = tx.execute(status -> {
            PasswordReset reset = lockOrCreate(email);
            long wait = reset.secondsUntilSendAllowed(now, props.resendCooldown(), props.sendWindow(),
                    props.maxSendsPerWindow());
            if (wait > 0) {
                log.info("Password reset code for {} not re-sent: wait {} s", mask(email), wait);
                return false;
            }
            if (!reserveGlobalSlot(now)) {
                log.warn("Password reset code for {} not sent: global send cap reached", mask(email));
                return false;
            }
            reset.recordSend(now, props.sendWindow(), digest(email, code), props.codeValidity());
            repository.saveAndFlush(reset);
            return true;
        });
        if (!Boolean.TRUE.equals(reserved)) {
            return generic;
        }
        try {
            mailer.sendPasswordResetCode(email, code, props.codeValidity());
            log.info("Password reset code sent to {}", mask(email));
        } catch (RuntimeException ex) {
            // Never reveals whether the account exists; the person can ask again after the cooldown.
            log.warn("Password reset e-mail could not be sent for {} ({})", mask(email), ex.getClass().getSimpleName());
        }
        return generic;
    }

    /** Step 2. Checks the code and, if right, saves the new password and uses the code up (one transaction). */
    public void resetPassword(String rawEmail, String code, String newPassword) {
        requireAvailable();
        String email = normalize(rawEmail);
        Instant now = clock.instant();
        Boolean done = tx.execute(status -> {
            PasswordReset reset = repository.findByEmailForUpdate(email).orElse(null);
            if (reset == null || !reset.hasLiveCode(now)) {
                return false;
            }
            if (!constantTimeEquals(reset.getCodeHash(), digest(email, code))) {
                if (reset.registerWrongAttempt() >= props.maxWrongAttempts()) {
                    reset.invalidateCode();
                }
                repository.saveAndFlush(reset);
                // The wrong attempt must persist, so the exception is raised after the commit (below).
                return false;
            }
            User user = userRepository.findByEmail(email).filter(u -> !u.isDeleted()).orElse(null);
            if (user == null) {
                reset.invalidateCode();
                repository.saveAndFlush(reset);
                return false;
            }
            user.setPassword(passwordEncoder.encode(newPassword));
            userRepository.saveAndFlush(user);
            userRepository.bumpSessionVersion(user.getId()); // signs out every existing session, same transaction
            reset.invalidateCode();
            repository.saveAndFlush(reset);
            return true;
        });
        if (!Boolean.TRUE.equals(done)) {
            throw new InvalidVerificationException(INVALID_CODE_MESSAGE);
        }
        log.info("Password reset completed for {}", mask(email));
    }

    // ------------------------------------------------------------------ helpers

    private void requireAvailable() {
        if (!props.required()) {
            throw new VerificationUnavailableException("Password reset by email is not enabled");
        }
        if (!mailer.isConfigured()) {
            throw new VerificationUnavailableException("Password reset is temporarily unavailable");
        }
    }

    private PasswordReset lockOrCreate(String email) {
        var existing = repository.findByEmailForUpdate(email);
        if (existing.isPresent()) {
            return existing.get();
        }
        try {
            return repository.saveAndFlush(new PasswordReset(email));
        } catch (DataIntegrityViolationException ex) {
            // A concurrent request created the row first; treat as "too soon", the person can retry.
            throw new VerificationRateLimitedException("Please try again in a moment", Duration.ofSeconds(5));
        }
    }

    private synchronized boolean reserveGlobalSlot(Instant now) {
        Instant cutoff = now.minus(props.sendWindow());
        while (!allSends.isEmpty() && allSends.peekFirst().isBefore(cutoff)) {
            allSends.pollFirst();
        }
        if (allSends.size() >= props.maxSendsPerWindowAllAddresses()) {
            return false;
        }
        allSends.addLast(now);
        return true;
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

    private static String normalize(String email) {
        return email.trim().toLowerCase();
    }

    static String mask(String email) {
        int at = email.indexOf('@');
        return at <= 1 ? "***" : email.charAt(0) + "***" + email.substring(at);
    }
}
