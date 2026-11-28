package com.grandvista.authservice.verification;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Whole auth service (real HTTP layer, security, H2) with a fake mailer: forgot password end to end. */
@SpringBootTest(properties = {
        "grandvista.registration.email-verification.required=true",
        "grandvista.registration.email-verification.from=sender@example.com",
        "grandvista.jwt.secret=MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWYtYXV0aC10ZXN0",
        "grandvista.internal.api-key=test-internal-key",
        "spring.datasource.url=jdbc:h2:mem:password-reset;DB_CLOSE_DELAY=-1",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "eureka.client.enabled=false"
})
@AutoConfigureMockMvc
class PasswordResetIntegrationTest {

    static class FakeMailer implements VerificationMailer {
        volatile boolean configured = true;
        final List<String> signupCodes = new ArrayList<>();
        final List<String> resetCodes = new ArrayList<>();
        @Override public boolean isConfigured() { return configured; }
        @Override public void sendCode(String toEmail, String code, Duration validFor) { signupCodes.add(code); }
        @Override public void sendAccountDeleted(String toEmail) { }
        @Override public void sendPasswordResetCode(String toEmail, String code, Duration validFor) { resetCodes.add(code); }
    }

    @TestConfiguration
    static class Config {
        @Bean
        @Primary
        FakeMailer fakeMailer() {
            return new FakeMailer();
        }
    }

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private FakeMailer mailer;

    @Autowired
    private com.grandvista.authservice.repository.UserRepository userRepository;

    private void send(String path, String body, int expected) throws Exception {
        mockMvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().is(expected));
    }

    private void register(String email, String password) throws Exception {
        send("/auth/register/send-code", "{\"email\":\"" + email + "\"}", 200);
        String code = mailer.signupCodes.get(mailer.signupCodes.size() - 1);
        String token = com.jayway.jsonpath.JsonPath.read(mockMvc.perform(
                        post("/auth/register/verify-code").contentType(MediaType.APPLICATION_JSON)
                                .content("{\"email\":\"" + email + "\",\"code\":\"" + code + "\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(), "$.verificationToken");
        send("/auth/register", "{\"name\":\"Meera Rao\",\"email\":\"" + email + "\",\"password\":\"" + password
                + "\",\"verificationToken\":\"" + token + "\"}", 201);
    }

    @Test
    void forgotThenResetChangesThePasswordEndToEnd() throws Exception {
        register("meera.reset@example.com", "OldPass123");
        send("/auth/login", "{\"email\":\"meera.reset@example.com\",\"password\":\"OldPass123\"}", 200);

        // public endpoints: no token needed, and the answer is the same for an unknown address
        send("/auth/password/forgot", "{\"email\":\"meera.reset@example.com\"}", 200);
        mockMvc.perform(post("/auth/password/forgot").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"nobody.here@example.com\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.message").value("If an account exists for this email, a reset code has been sent"));
        assertThat(mailer.resetCodes).isNotEmpty();
        String code = mailer.resetCodes.get(mailer.resetCodes.size() - 1);

        // wrong code and weak password are refused and change nothing
        String wrong = code.equals("000000") ? "000001" : "000000";
        send("/auth/password/reset", "{\"email\":\"meera.reset@example.com\",\"code\":\"" + wrong
                + "\",\"newPassword\":\"NewPass456\"}", 400);
        send("/auth/password/reset", "{\"email\":\"meera.reset@example.com\",\"code\":\"" + code
                + "\",\"newPassword\":\"short\"}", 400);
        send("/auth/login", "{\"email\":\"meera.reset@example.com\",\"password\":\"OldPass123\"}", 200);

        // right code and valid password: new password works, old one does not, the code is single use
        mockMvc.perform(post("/auth/password/reset").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"meera.reset@example.com\",\"code\":\"" + code
                                + "\",\"newPassword\":\"NewPass456\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.message").exists());
        send("/auth/login", "{\"email\":\"meera.reset@example.com\",\"password\":\"NewPass456\"}", 200);
        send("/auth/login", "{\"email\":\"meera.reset@example.com\",\"password\":\"OldPass123\"}", 401);
        send("/auth/password/reset", "{\"email\":\"meera.reset@example.com\",\"code\":\"" + code
                + "\",\"newPassword\":\"Third789a\"}", 400);
    }

    private String loginToken(String email, String password) throws Exception {
        return com.jayway.jsonpath.JsonPath.read(mockMvc.perform(post("/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\",\"password\":\"" + password + "\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(), "$.accessToken");
    }

    private int meStatus(String token) throws Exception {
        return mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/auth/me")
                .header("Authorization", "Bearer " + token)).andReturn().getResponse().getStatus();
    }

    @Test
    void resetRefusesEveryTokenIssuedBeforeItAndAcceptsLaterOnes() throws Exception {
        String email = "kiran.sessions@example.com";
        register(email, "OldPass123");
        String oldToken1 = loginToken(email, "OldPass123");
        String oldToken2 = loginToken(email, "OldPass123");
        assertThat(meStatus(oldToken1)).isEqualTo(200);
        assertThat(meStatus(oldToken2)).isEqualTo(200);

        send("/auth/password/forgot", "{\"email\":\"" + email + "\"}", 200);
        String code = mailer.resetCodes.get(mailer.resetCodes.size() - 1);
        send("/auth/password/reset", "{\"email\":\"" + email + "\",\"code\":\"" + code
                + "\",\"newPassword\":\"NewPass456\"}", 200);

        // both old sessions are refused at once, many parallel requests included
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(16);
        java.util.List<java.util.concurrent.Future<Integer>> results = new java.util.ArrayList<>();
        for (int i = 0; i < 32; i++) {
            final String t = i % 2 == 0 ? oldToken1 : oldToken2;
            results.add(pool.submit(() -> meStatus(t)));
        }
        for (java.util.concurrent.Future<Integer> f : results) {
            assertThat(f.get(20, java.util.concurrent.TimeUnit.SECONDS)).isEqualTo(401);
        }
        pool.shutdownNow();

        // the account-status answer the other services use shows the new version
        Long id = userRepository.findByEmail(email).orElseThrow().getId();
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .get("/internal/users/" + id + "/status").header("X-Internal-Api-Key", "test-internal-key"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.sessionVersion").value(1));

        // a token issued right after the reset works, even in the same second
        String newToken = loginToken(email, "NewPass456");
        assertThat(meStatus(newToken)).isEqualTo(200);
        // the old token stays refused for good
        assertThat(meStatus(oldToken1)).isEqualTo(401);
    }

    @Test
    void accountThatNeverChangedItsPasswordKeepsItsSessions() throws Exception {
        String email = "lakshmi.nochange@example.com";
        register(email, "OldPass123");
        String token = loginToken(email, "OldPass123");
        loginToken(email, "OldPass123");
        assertThat(meStatus(token)).isEqualTo(200);
    }

    @Autowired
    private org.springframework.transaction.PlatformTransactionManager txManager;

    @Test
    void concurrentPasswordChangesNeverLoseASessionVersionIncrement() throws Exception {
        String email = "nikhil.race@example.com";
        register(email, "OldPass123");
        Long id = userRepository.findByEmail(email).orElseThrow().getId();
        org.springframework.transaction.support.TransactionTemplate tx =
                new org.springframework.transaction.support.TransactionTemplate(txManager);
        int threads = 20;
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(threads);
        java.util.concurrent.CountDownLatch start = new java.util.concurrent.CountDownLatch(1);
        java.util.List<java.util.concurrent.Future<?>> fs = new java.util.ArrayList<>();
        for (int i = 0; i < threads; i++) {
            fs.add(pool.submit(() -> {
                start.await();
                // like a reset or admin change: edit the password on a loaded entity, then bump, one transaction
                tx.executeWithoutResult(st -> {
                    com.grandvista.authservice.entity.User u = userRepository.findById(id).orElseThrow();
                    u.setPassword(u.getPassword());
                    userRepository.saveAndFlush(u);
                    userRepository.bumpSessionVersion(id);
                });
                return null;
            }));
        }
        start.countDown();
        for (java.util.concurrent.Future<?> f : fs) {
            f.get(30, java.util.concurrent.TimeUnit.SECONDS);
        }
        pool.shutdownNow();
        assertThat(userRepository.findById(id).orElseThrow().currentSessionVersion()).isEqualTo(threads);
    }

    @Test
    void malformedRequestsAreRejectedAndFeatureFailsClosedWithoutMail() throws Exception {
        send("/auth/password/forgot", "{\"email\":\"not-an-email\"}", 400);
        send("/auth/password/reset", "{\"email\":\"a@example.com\",\"code\":\"12\",\"newPassword\":\"NewPass456\"}", 400);
        mailer.configured = false;
        try {
            send("/auth/password/forgot", "{\"email\":\"a@example.com\"}", 503);
            send("/auth/password/reset", "{\"email\":\"a@example.com\",\"code\":\"123456\",\"newPassword\":\"NewPass456\"}", 503);
        } finally {
            mailer.configured = true;
        }
    }
}
