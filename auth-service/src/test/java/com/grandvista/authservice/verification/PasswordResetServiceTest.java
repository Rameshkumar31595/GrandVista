package com.grandvista.authservice.verification;

import com.grandvista.authservice.config.JwtProperties;
import com.grandvista.authservice.entity.Role;
import com.grandvista.authservice.entity.User;
import com.grandvista.authservice.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DataJpaTest
class PasswordResetServiceTest {

    static class MutableClock extends Clock {
        Instant now = Instant.parse("2030-01-01T10:00:00Z");
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }

    static class FakeMailer implements VerificationMailer {
        boolean configured = true;
        boolean failing = false;
        final List<String> resetCodes = new ArrayList<>();
        final List<String> resetRecipients = new ArrayList<>();
        final List<String> signupCodes = new ArrayList<>();
        @Override public boolean isConfigured() { return configured; }
        @Override public void sendCode(String toEmail, String code, Duration validFor) { signupCodes.add(code); }
        @Override public void sendAccountDeleted(String toEmail) { }
        @Override public void sendPasswordResetCode(String toEmail, String code, Duration validFor) {
            if (failing) {
                throw new RuntimeException("smtp down");
            }
            resetRecipients.add(toEmail);
            resetCodes.add(code);
        }
        String last() { return resetCodes.get(resetCodes.size() - 1); }
    }

    @Autowired
    private PasswordResetRepository repository;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private PlatformTransactionManager txManager;

    private final PasswordEncoder encoder = new BCryptPasswordEncoder(4);
    private MutableClock clock;
    private FakeMailer mailer;

    @BeforeEach
    void setUp() {
        clock = new MutableClock();
        mailer = new FakeMailer();
        userRepository.saveAndFlush(new User("Asha", "asha@example.com", encoder.encode("OldPass123"), Role.ROLE_USER));
    }

    private PasswordResetService service(boolean required, int allAddressesCap) {
        EmailVerificationProperties props = new EmailVerificationProperties(required, "sender@example.com",
                Duration.ofMinutes(10), Duration.ofMinutes(30), Duration.ofMinutes(1), Duration.ofHours(1), 5, 5,
                allAddressesCap);
        return new PasswordResetService(repository, userRepository, mailer, props,
                new TransactionTemplate(txManager), encoder, clock,
                new JwtProperties("c2VjcmV0LXNlY3JldC1zZWNyZXQtc2VjcmV0LXNlY3JldC0xMjM0", 60, "issuer"));
    }

    private PasswordResetService service() {
        return service(true, 60);
    }

    private boolean passwordIs(String plain) {
        return encoder.matches(plain, userRepository.findByEmail("asha@example.com").orElseThrow().getPassword());
    }

    @Test
    void sendsSixDigitCodeToExistingAccountAndStoresOnlyADigest() {
        service().requestCode("  Asha@Example.com ");
        assertThat(mailer.resetRecipients).containsExactly("asha@example.com");
        assertThat(mailer.last()).matches("\\d{6}");
        assertThat(mailer.signupCodes).isEmpty();
        PasswordReset row = repository.findAll().get(0);
        assertThat(row.getCodeHash()).hasSize(64).doesNotContain(mailer.last());
    }

    @Test
    void correctCodeSetsNewPasswordOnceAndOldPasswordStopsWorking() {
        PasswordResetService s = service();
        s.requestCode("asha@example.com");
        String code = mailer.last();
        s.resetPassword("asha@example.com", code, "NewPass456");
        assertThat(passwordIs("NewPass456")).isTrue();
        assertThat(passwordIs("OldPass123")).isFalse();
        assertThat(userRepository.findByEmail("asha@example.com").orElseThrow().getPassword())
                .startsWith("$2").doesNotContain("NewPass456");
        // the code works once
        assertThatThrownBy(() -> s.resetPassword("asha@example.com", code, "Another789"))
                .isInstanceOf(InvalidVerificationException.class);
        assertThat(passwordIs("NewPass456")).isTrue();
    }

    @Test
    void unknownAddressGetsTheSameAnswerAndNoMailAndNoRow() {
        PasswordResetService s = service();
        var known = s.requestCode("asha@example.com");
        var unknown = s.requestCode("nobody@example.com");
        assertThat(unknown).isEqualTo(known);
        assertThat(mailer.resetRecipients).containsExactly("asha@example.com");
        assertThat(repository.findAll()).hasSize(1);
        assertThatThrownBy(() -> s.resetPassword("nobody@example.com", "123456", "NewPass456"))
                .isInstanceOf(InvalidVerificationException.class);
    }

    @Test
    void accountBeingDeletedGetsNoCodeAndCannotReset() {
        PasswordResetService s = service();
        s.requestCode("asha@example.com");
        String code = mailer.last();
        User u = userRepository.findByEmail("asha@example.com").orElseThrow();
        u.softDelete();
        userRepository.saveAndFlush(u);
        mailer.resetCodes.clear();
        s.requestCode("asha@example.com");
        assertThat(mailer.resetCodes).isEmpty();
        assertThatThrownBy(() -> s.resetPassword("asha@example.com", code, "NewPass456"))
                .isInstanceOf(InvalidVerificationException.class);
        assertThat(passwordIs("OldPass123")).isTrue();
    }

    @Test
    void demoAddressesNeverGetMail() {
        service().requestCode("demo.ramesh@demo.grandvista.local");
        assertThat(mailer.resetCodes).isEmpty();
    }

    @Test
    void wrongCodeLeavesPasswordAndTooManyWrongTriesKillTheRealCode() {
        PasswordResetService s = service();
        s.requestCode("asha@example.com");
        String real = mailer.last();
        String wrong = real.equals("000000") ? "000001" : "000000";
        for (int i = 0; i < 5; i++) {
            assertThatThrownBy(() -> s.resetPassword("asha@example.com", wrong, "NewPass456"))
                    .isInstanceOf(InvalidVerificationException.class);
        }
        assertThatThrownBy(() -> s.resetPassword("asha@example.com", real, "NewPass456"))
                .as("code was killed by the wrong-attempt limit").isInstanceOf(InvalidVerificationException.class);
        assertThat(passwordIs("OldPass123")).isTrue();
    }

    @Test
    void expiredCodeIsRefused() {
        PasswordResetService s = service();
        s.requestCode("asha@example.com");
        clock.now = clock.now.plus(Duration.ofMinutes(10)).plusSeconds(1);
        assertThatThrownBy(() -> s.resetPassword("asha@example.com", mailer.last(), "NewPass456"))
                .isInstanceOf(InvalidVerificationException.class);
        assertThat(passwordIs("OldPass123")).isTrue();
    }

    @Test
    void newCodeReplacesTheOldOneAfterTheCooldown() {
        PasswordResetService s = service();
        s.requestCode("asha@example.com");
        String first = mailer.last();
        s.requestCode("asha@example.com");                       // inside the 1 minute cooldown: no new mail
        assertThat(mailer.resetCodes).hasSize(1);
        clock.now = clock.now.plusSeconds(61);
        s.requestCode("asha@example.com");
        assertThat(mailer.resetCodes).hasSize(2);
        String second = mailer.last();
        if (!first.equals(second)) {
            assertThatThrownBy(() -> s.resetPassword("asha@example.com", first, "NewPass456"))
                    .isInstanceOf(InvalidVerificationException.class);
        }
        s.resetPassword("asha@example.com", second, "NewPass456");
        assertThat(passwordIs("NewPass456")).isTrue();
    }

    @Test
    void hourlyCapAndGlobalCapStopMoreMailButNeverRevealAnything() {
        PasswordResetService s = service();
        for (int i = 0; i < 8; i++) {
            s.requestCode("asha@example.com");
            clock.now = clock.now.plusSeconds(61);
        }
        assertThat(mailer.resetCodes).as("5 per hour per address").hasSize(5);

        mailer = new FakeMailer();
        PasswordResetService capped = service(true, 1);
        userRepository.saveAndFlush(new User("Ben", "ben@example.com", "hash", Role.ROLE_USER));
        capped.requestCode("ben@example.com");
        capped.requestCode("asha@example.com");                   // second send in the window is over the global cap
        assertThat(mailer.resetCodes).hasSize(1);
    }

    @Test
    void mailFailureStillGivesTheGenericAnswer() {
        mailer.failing = true;
        var answer = service().requestCode("asha@example.com");
        assertThat(answer.message()).contains("If an account exists");
    }

    @Test
    void failsClosedWhenFeatureIsOffOrMailIsNotConfigured() {
        assertThatThrownBy(() -> service(false, 60).requestCode("asha@example.com"))
                .isInstanceOf(VerificationUnavailableException.class);
        assertThatThrownBy(() -> service(false, 60).resetPassword("asha@example.com", "123456", "NewPass456"))
                .isInstanceOf(VerificationUnavailableException.class);
        mailer.configured = false;
        assertThatThrownBy(() -> service().requestCode("asha@example.com"))
                .isInstanceOf(VerificationUnavailableException.class);
    }

    @Test
    void withoutARequestedResetCodeAnyCodeIsRefused() {
        PasswordResetService s = service();
        // no reset code requested: any code is refused, even one that a sign-up flow could have produced
        assertThatThrownBy(() -> s.resetPassword("asha@example.com", "123456", "NewPass456"))
                .isInstanceOf(InvalidVerificationException.class);
    }
}
