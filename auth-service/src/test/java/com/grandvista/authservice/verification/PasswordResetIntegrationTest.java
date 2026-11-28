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
        assertThat(mailer.resetCodes).hasSize(1);
        String code = mailer.resetCodes.get(0);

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
