package com.grandvista.paymentservice.controller;

import com.grandvista.paymentservice.config.SecurityConfig;
import com.grandvista.paymentservice.security.SecurityErrorWriter;
import com.grandvista.paymentservice.service.PaymentService;
import com.grandvista.paymentservice.util.AuthenticatedUser;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = {PaymentController.class, InternalPaymentController.class},
        properties = "grandvista.internal.api-key=test-internal-key")
@Import({PaymentSecurityTest.TestClock.class, SecurityConfig.class, SecurityErrorWriter.class})
class PaymentSecurityTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private com.grandvista.paymentservice.security.AuthStatusClient authStatusClient;

    @org.junit.jupiter.api.BeforeEach
    void accountsAreActive() {
        org.mockito.Mockito.when(authStatusClient.fetch(org.mockito.ArgumentMatchers.anyLong())).thenAnswer(inv ->
                new com.grandvista.paymentservice.security.AccountStatus(true, false, (Long) inv.getArgument(0) == 900L ? "ROLE_ADMIN" : "ROLE_USER"));
    }

    @MockitoBean
    private PaymentService paymentService;
    @MockitoBean
    private JwtDecoder jwtDecoder;

    @Test
    void paymentHistoryRequiresToken() throws Exception {
        mockMvc.perform(get("/payments/my")).andExpect(status().isUnauthorized());
    }

    @Test
    void listingAllPaymentsRequiresAdmin() throws Exception {
        mockMvc.perform(get("/payments").with(jwt().jwt(j -> j.subject("5").claim("roles", java.util.List.of("ROLE_USER"))).authorities(new SimpleGrantedAuthority("ROLE_USER"))))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/payments").with(jwt().jwt(j -> j.subject("900").claim("roles", java.util.List.of("ROLE_ADMIN"))).authorities(new SimpleGrantedAuthority("ROLE_ADMIN"))))
                .andExpect(status().isOk());
    }

    @Test
    void browserCannotCreatePaymentWithoutServiceKey() throws Exception {
        mockMvc.perform(post("/internal/payments").contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"bookingId":1,"amount":100,"method":"UPI"}""")
                        .with(jwt().jwt(j -> j.subject("7").claim("roles", java.util.List.of("ROLE_USER"))).authorities(new SimpleGrantedAuthority("ROLE_USER"))))
                .andExpect(status().isForbidden());
    }

    @Test
    void trustedServiceWithKeyButNoTokenCanLookUpAndRefundAsSystem() throws Exception {
        mockMvc.perform(get("/internal/payments/booking/42").header("X-Internal-Api-Key", "test-internal-key"))
                .andExpect(status().isOk());
        mockMvc.perform(post("/internal/payments/5/refund").header("X-Internal-Api-Key", "test-internal-key"))
                .andExpect(status().isOk());
        verify(paymentService).refund(5L, AuthenticatedUser.SYSTEM);
    }

    @Test
    void internalEndpointsStayClosedWithoutTheServiceKey() throws Exception {
        mockMvc.perform(get("/internal/payments/booking/42")).andExpect(status().isForbidden());
        mockMvc.perform(get("/internal/payments/booking/42").header("X-Internal-Api-Key", "wrong-key"))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/internal/payments/5/refund")).andExpect(status().isForbidden());
    }

    @Test
    void invalidTokenIsStillRejectedEvenWithTheServiceKey() throws Exception {
        when(jwtDecoder.decode("forged")).thenThrow(new BadJwtException("bad signature"));

        mockMvc.perform(get("/internal/payments/booking/42").header("X-Internal-Api-Key", "test-internal-key")
                        .header("Authorization", "Bearer forged"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void invalidPaymentRequestIsRejected() throws Exception {
        mockMvc.perform(post("/internal/payments").contentType(MediaType.APPLICATION_JSON)
                        .header("X-Internal-Api-Key", "test-internal-key")
                        .content("""
                                {"bookingId":1,"amount":-5}""")
                        .with(jwt().jwt(j -> j.subject("7").claim("roles", java.util.List.of("ROLE_USER"))).authorities(new SimpleGrantedAuthority("ROLE_USER"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.validationErrors.amount").exists())
                .andExpect(jsonPath("$.validationErrors.method").exists());
    }

    @org.springframework.boot.test.context.TestConfiguration
    static class TestClock {
        @org.springframework.context.annotation.Bean
        java.time.Clock clock() { return java.time.Clock.systemUTC(); }
    }

    // ---- password change signs old tokens out through the real security chain
    @Test
    void tokenIssuedBeforeAPasswordChangeIsRefusedOnTheNextRequestAndANewOneIsNot() throws Exception {
        org.mockito.Mockito.when(authStatusClient.fetch(org.mockito.ArgumentMatchers.anyLong())).thenAnswer(inv ->
                new com.grandvista.paymentservice.security.AccountStatus(true, false, "ROLE_USER", 1)); // the password was changed once
        mockMvc.perform(get("/payments/my").with(jwt().jwt(j -> j.subject("5").claim("roles", java.util.List.of("ROLE_USER")).claim("sv", 0))
                        .authorities(new SimpleGrantedAuthority("ROLE_USER"))))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.message").value("Your password was changed, please sign in again"));
        mockMvc.perform(get("/payments/my").with(jwt().jwt(j -> j.subject("5").claim("roles", java.util.List.of("ROLE_USER")).claim("sv", 1))
                        .authorities(new SimpleGrantedAuthority("ROLE_USER"))))
                .andExpect(result -> org.junit.jupiter.api.Assertions.assertNotEquals(401, result.getResponse().getStatus()));
    }
}
