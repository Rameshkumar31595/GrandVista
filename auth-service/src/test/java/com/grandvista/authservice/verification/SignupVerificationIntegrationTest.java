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
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Whole auth service (real HTTP layer, security, database on H2) with signup verification ON and a fake mailer. */
@SpringBootTest(properties = {
        "grandvista.registration.email-verification.required=true",
        "grandvista.registration.email-verification.from=sender@example.com",
        "grandvista.jwt.secret=MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWYtYXV0aC10ZXN0",
        "grandvista.internal.api-key=test-internal-key",
        "spring.datasource.url=jdbc:h2:mem:signup-verification;DB_CLOSE_DELAY=-1",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "eureka.client.enabled=false"
})
@AutoConfigureMockMvc
class SignupVerificationIntegrationTest {

    static class FakeMailer implements VerificationMailer {
        @Override public void sendAccountDeleted(String toEmail) { }
        @Override public void sendPasswordResetCode(String toEmail, String code, Duration validFor) { resetCodes.add(code); }
        final List<String> resetCodes = new ArrayList<>();
        volatile boolean configured = true;
        final List<String> codes = new ArrayList<>();
        @Override public boolean isConfigured() { return configured; }
        @Override public void sendCode(String toEmail, String code, Duration validFor) { codes.add(code); }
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
    private ObjectMapper objectMapper;

    private String json(String body) {
        return body;
    }

    @Test
    void fullSignupFlowAndNoDirectRegistrationBypass() throws Exception {
        mailer.configured = true;
        mockMvc.perform(get("/auth/register/config")).andExpect(status().isOk())
                .andExpect(jsonPath("$.emailVerificationRequired").value(true))
                .andExpect(jsonPath("$.emailVerificationAvailable").value(true));

        String register = """
                {"name":"Asha Rao","email":"asha.flow@example.com","password":"Secret123"%s}""";

        // 1. direct registration without any proof is refused and nothing is created
        mockMvc.perform(post("/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content(register.formatted(""))).andExpect(status().isBadRequest());
        mockMvc.perform(post("/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"asha.flow@example.com\",\"password\":\"Secret123\"}"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(post("/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content(register.formatted(",\"verificationToken\":\"guess\""))).andExpect(status().isBadRequest());

        // 2. send code, wrong code, then the right code
        mockMvc.perform(post("/auth/register/send-code").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"asha.flow@example.com\"}")).andExpect(status().isOk());
        assertThat(mailer.codes).hasSize(1);
        String code = mailer.codes.get(0);
        String wrong = code.equals("000000") ? "111111" : "000000";
        mockMvc.perform(post("/auth/register/verify-code").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"asha.flow@example.com\",\"code\":\"" + wrong + "\"}"))
                .andExpect(status().isBadRequest());
        // second send inside the cooldown is refused with Retry-After
        mockMvc.perform(post("/auth/register/send-code").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"asha.flow@example.com\"}")).andExpect(status().isTooManyRequests());
        MvcResult ok = mockMvc.perform(post("/auth/register/verify-code").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"asha.flow@example.com\",\"code\":\"" + code + "\"}"))
                .andExpect(status().isOk()).andReturn();
        JsonNode body = objectMapper.readTree(ok.getResponse().getContentAsString());
        String token = body.get("verificationToken").asText();

        // 3. the token only works for this address, once
        mockMvc.perform(post("/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Mallory\",\"email\":\"other@example.com\",\"password\":\"Secret123\","
                                + "\"verificationToken\":\"" + token + "\"}")).andExpect(status().isBadRequest());
        mockMvc.perform(post("/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content(register.formatted(",\"verificationToken\":\"" + token + "\"")))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.role").value("ROLE_USER"));
        mockMvc.perform(post("/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content(register.formatted(",\"verificationToken\":\"" + token + "\"")))
                .andExpect(status().is4xxClientError());

        // 4. the new account can log in, and the address cannot get another code
        mockMvc.perform(post("/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"asha.flow@example.com\",\"password\":\"Secret123\"}"))
                .andExpect(status().isOk());
        mockMvc.perform(post("/auth/register/send-code").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"asha.flow@example.com\"}")).andExpect(status().isConflict());
    }

    @Test
    void brokenMailSetupFailsClosedAndLoginStillWorks() throws Exception {
        mailer.configured = false;
        try {
            mockMvc.perform(get("/auth/register/config")).andExpect(status().isOk())
                    .andExpect(jsonPath("$.emailVerificationRequired").value(true))
                    .andExpect(jsonPath("$.emailVerificationAvailable").value(false));
            mockMvc.perform(post("/auth/register/send-code").contentType(MediaType.APPLICATION_JSON)
                            .content("{\"email\":\"closed@example.com\"}")).andExpect(status().isServiceUnavailable());
            mockMvc.perform(post("/auth/register").contentType(MediaType.APPLICATION_JSON)
                            .content("{\"name\":\"No Token\",\"email\":\"closed@example.com\",\"password\":\"Secret123\"}"))
                    .andExpect(status().isBadRequest());
            // login of an unknown user is a normal 401, not a 5xx: the auth service itself is healthy
            mockMvc.perform(post("/auth/login").contentType(MediaType.APPLICATION_JSON)
                            .content("{\"email\":\"closed@example.com\",\"password\":\"Secret123\"}"))
                    .andExpect(status().isUnauthorized());
        } finally {
            mailer.configured = true;
        }
    }
}
