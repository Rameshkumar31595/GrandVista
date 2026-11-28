package com.grandvista.authservice.verification;

import com.grandvista.authservice.config.JwtProperties;
import com.grandvista.authservice.entity.Role;
import com.grandvista.authservice.entity.User;
import com.grandvista.authservice.exception.DuplicateEmailException;
import com.grandvista.authservice.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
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
class EmailVerificationServiceTest {

    static class MutableClock extends Clock {
        Instant now = Instant.parse("2030-01-01T10:00:00Z");
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }

    /** Test mailer: remembers the last code so tests can use it. */
    static class FakeMailer implements VerificationMailer {
        @Override public void sendAccountDeleted(String toEmail) { }
        @Override public void sendPasswordResetCode(String toEmail, String code, Duration validFor) { }
        boolean configured = true;
        boolean failing = false;
        final List<String> codes = new ArrayList<>();
        final List<String> recipients = new ArrayList<>();
        @Override public boolean isConfigured() { return configured; }
        @Override public void sendCode(String toEmail, String code, Duration validFor) {
            if (failing) {
                throw new RuntimeException("smtp down");
            }
            recipients.add(toEmail);
            codes.add(code);
        }
        String last() { return codes.get(codes.size() - 1); }
    }

    @Autowired
    private EmailVerificationRepository repository;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private PlatformTransactionManager txManager;

    private MutableClock clock;
    private FakeMailer mailer;

    @BeforeEach
    void setUp() {
        clock = new MutableClock();
        mailer = new FakeMailer();
    }

    private EmailVerificationService service(boolean required, int allAddressesCap) {
        EmailVerificationProperties props = new EmailVerificationProperties(required, "sender@example.com",
                Duration.ofMinutes(10), Duration.ofMinutes(30), Duration.ofMinutes(1), Duration.ofHours(1), 5, 5,
                allAddressesCap);
        return new EmailVerificationService(repository, userRepository, mailer, props,
                new TransactionTemplate(txManager), clock,
                new JwtProperties("c2VjcmV0LXNlY3JldC1zZWNyZXQtc2VjcmV0LXNlY3JldC0xMjM0", 60, "issuer"));
    }

    private EmailVerificationService service() {
        return service(true, 60);
    }

    @Test
    void sendsSixDigitCodeAndStoresOnlyADigest() {
        EmailVerificationService s = service();
        s.sendCode("  Guest@Example.com ");
        assertThat(mailer.recipients).containsExactly("guest@example.com");
        assertThat(mailer.last()).matches("\\d{6}");
        EmailVerification row = repository.findByEmail("guest@example.com").orElseThrow();
        assertThat(row.getCodeHash()).hasSize(64).doesNotContain(mailer.last());
    }

    @Test
    void correctCodeGivesSingleUseTokenForThatAddressOnly() {
        EmailVerificationService s = service();
        s.sendCode("guest@example.com");
        String token = s.verifyCode("guest@example.com", mailer.last()).verificationToken();
        assertThat(token).isNotBlank();
        assertThat(repository.findByEmail("guest@example.com").orElseThrow().getTokenHash())
                .isNotEqualTo(token).hasSize(64);

        assertThatThrownBy(() -> s.requireValidTokenAndConsume("other@example.com", token))
                .isInstanceOf(InvalidVerificationException.class);
        s.requireValidTokenAndConsume("guest@example.com", token);            // consumed
        assertThatThrownBy(() -> s.requireValidTokenAndConsume("guest@example.com", token))
                .isInstanceOf(InvalidVerificationException.class);            // single use
        // the code cannot be used again either
        assertThatThrownBy(() -> s.verifyCode("guest@example.com", mailer.last()))
                .isInstanceOf(InvalidVerificationException.class);
    }

    @Test
    void registrationWithoutOrWithWrongTokenIsRefusedWhenRequired() {
        EmailVerificationService s = service();
        assertThatThrownBy(() -> s.requireValidTokenAndConsume("guest@example.com", null))
                .isInstanceOf(InvalidVerificationException.class);
        assertThatThrownBy(() -> s.requireValidTokenAndConsume("guest@example.com", "made-up"))
                .isInstanceOf(InvalidVerificationException.class);
        s.sendCode("guest@example.com");
        assertThatThrownBy(() -> s.requireValidTokenAndConsume("guest@example.com", mailer.last()))
                .as("the e-mailed code is not a token").isInstanceOf(InvalidVerificationException.class);
    }

    @Test
    void whenNotRequiredRegistrationIsUnchanged() {
        service(false, 60).requireValidTokenAndConsume("guest@example.com", null);
        assertThat(service(false, 60).isRequired()).isFalse();
        assertThatThrownBy(() -> service(false, 60).sendCode("guest@example.com"))
                .isInstanceOf(VerificationUnavailableException.class);
    }

    @Test
    void failsClosedWhenRequiredButMailIsNotConfigured() {
        mailer.configured = false;
        EmailVerificationService s = service();
        assertThat(s.isRequired()).isTrue();
        assertThat(s.isAvailable()).isFalse();
        assertThatThrownBy(() -> s.sendCode("guest@example.com")).isInstanceOf(VerificationUnavailableException.class);
        assertThatThrownBy(() -> s.verifyCode("guest@example.com", "123456"))
                .isInstanceOf(VerificationUnavailableException.class);
        // and unverified registration is still refused: verification is NOT silently switched off
        assertThatThrownBy(() -> s.requireValidTokenAndConsume("guest@example.com", "anything"))
                .isInstanceOf(InvalidVerificationException.class);
    }

    @Test
    void resendIsLimitedByCooldownThenAllowed() {
        EmailVerificationService s = service();
        s.sendCode("guest@example.com");
        assertThatThrownBy(() -> s.sendCode("guest@example.com")).isInstanceOf(VerificationRateLimitedException.class);
        clock.now = clock.now.plusSeconds(61);
        s.sendCode("guest@example.com");
        assertThat(mailer.codes).hasSize(2);
    }

    @Test
    void hourlyCapPerAddress() {
        EmailVerificationService s = service();
        for (int i = 0; i < 5; i++) {
            s.sendCode("guest@example.com");
            clock.now = clock.now.plusSeconds(61);
        }
        assertThatThrownBy(() -> s.sendCode("guest@example.com")).isInstanceOf(VerificationRateLimitedException.class);
        clock.now = clock.now.plus(Duration.ofHours(1));
        s.sendCode("guest@example.com");
        assertThat(mailer.codes).hasSize(6);
    }

    @Test
    void capOnAllAddressesTogether() {
        EmailVerificationService s = service(true, 3);
        s.sendCode("a@example.com");
        s.sendCode("b@example.com");
        s.sendCode("c@example.com");
        assertThatThrownBy(() -> s.sendCode("d@example.com")).isInstanceOf(VerificationRateLimitedException.class);
    }

    @Test
    void fiveWrongCodesKillTheCodeEvenIfTheRightOneIsThenTyped() {
        EmailVerificationService s = service();
        s.sendCode("guest@example.com");
        String good = mailer.last();
        String wrong = good.equals("000000") ? "111111" : "000000";
        for (int i = 0; i < 5; i++) {
            assertThatThrownBy(() -> s.verifyCode("guest@example.com", wrong))
                    .isInstanceOf(InvalidVerificationException.class);
        }
        assertThatThrownBy(() -> s.verifyCode("guest@example.com", good))
                .isInstanceOf(InvalidVerificationException.class);
        // a fresh code works again after the cooldown
        clock.now = clock.now.plusSeconds(61);
        s.sendCode("guest@example.com");
        assertThat(s.verifyCode("guest@example.com", mailer.last()).verificationToken()).isNotBlank();
    }

    @Test
    void expiredCodeAndExpiredTokenAreRejected() {
        EmailVerificationService s = service();
        s.sendCode("guest@example.com");
        clock.now = clock.now.plus(Duration.ofMinutes(11));
        assertThatThrownBy(() -> s.verifyCode("guest@example.com", mailer.last()))
                .isInstanceOf(InvalidVerificationException.class);

        clock.now = clock.now.plusSeconds(61);
        s.sendCode("guest@example.com");
        String token = s.verifyCode("guest@example.com", mailer.last()).verificationToken();
        clock.now = clock.now.plus(Duration.ofMinutes(31));
        assertThatThrownBy(() -> s.requireValidTokenAndConsume("guest@example.com", token))
                .isInstanceOf(InvalidVerificationException.class);
    }

    @Test
    void newCodeInvalidatesTheOldOneAndAnUnissuedTokenIsNotKept() {
        EmailVerificationService s = service();
        s.sendCode("guest@example.com");
        String first = mailer.last();
        clock.now = clock.now.plusSeconds(61);
        s.sendCode("guest@example.com");
        String second = mailer.last();
        if (!first.equals(second)) {
            assertThatThrownBy(() -> s.verifyCode("guest@example.com", first))
                    .isInstanceOf(InvalidVerificationException.class);
        }
        assertThat(s.verifyCode("guest@example.com", second).verificationToken()).isNotBlank();
    }

    @Test
    void mailFailureIsReportedAsUnavailableAndNothingElseBreaks() {
        mailer.failing = true;
        EmailVerificationService s = service();
        assertThatThrownBy(() -> s.sendCode("guest@example.com")).isInstanceOf(VerificationUnavailableException.class);
        mailer.failing = false;
        clock.now = clock.now.plusSeconds(61);
        s.sendCode("guest@example.com");                       // recovers by itself
        assertThat(mailer.codes).hasSize(1);
    }

    @Test
    void alreadyRegisteredAddressGetsNoCode() {
        userRepository.saveAndFlush(new User("Existing", "taken@example.com", "hash", Role.ROLE_USER));
        assertThatThrownBy(() -> service().sendCode("Taken@Example.com")).isInstanceOf(DuplicateEmailException.class);
        assertThat(mailer.codes).isEmpty();
    }

    @Test
    void codeEmailTemplateAndMasking() {
        var m = SmtpVerificationMailer.buildMessage("sender@example.com", "guest@example.com", "123456",
                Duration.ofMinutes(10));
        assertThat(m.getSubject()).isEqualTo("Your GrandVista verification code");
        assertThat(m.getText()).contains("123456", "10 minutes");
        assertThat(EmailVerificationService.mask("guest@example.com")).isEqualTo("g***@example.com");
    }
}
