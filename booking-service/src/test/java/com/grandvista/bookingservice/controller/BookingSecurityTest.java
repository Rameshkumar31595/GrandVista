package com.grandvista.bookingservice.controller;

import com.grandvista.bookingservice.config.SecurityConfig;
import com.grandvista.bookingservice.notification.BookingConfirmationNotifier;
import com.grandvista.bookingservice.security.SecurityErrorWriter;
import com.grandvista.bookingservice.service.BookingService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = {BookingController.class, InternalUserGateController.class},
        properties = "grandvista.internal.api-key=test-internal-key")
@Import({BookingSecurityTest.TestClock.class, SecurityConfig.class, SecurityErrorWriter.class})
class BookingSecurityTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private com.grandvista.bookingservice.security.AuthStatusClient authStatusClient;

    @org.junit.jupiter.api.BeforeEach
    void accountsAreActive() {
        org.mockito.Mockito.when(authStatusClient.fetch(org.mockito.ArgumentMatchers.anyLong())).thenAnswer(inv ->
                new com.grandvista.bookingservice.security.AccountStatus(true, false, (Long) inv.getArgument(0) == 900L ? "ROLE_ADMIN" : "ROLE_USER"));
    }

    @MockitoBean
    private com.grandvista.bookingservice.service.UserDeletionGateService gateService;
    @MockitoBean
    private BookingService bookingService;
    @MockitoBean
    private BookingConfirmationNotifier confirmationNotifier;
    @MockitoBean
    private JwtDecoder jwtDecoder;

    @Test
    void bookingWithoutTokenReturns401() throws Exception {
        mockMvc.perform(post("/bookings").contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"roomId":10,"checkIn":"2030-09-20","checkOut":"2030-09-23","numberOfGuests":2}"""))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.message").value(
                        "Authentication required: provide a valid 'Authorization: Bearer <token>' header"));
    }

    @Test
    void userCannotListAllBookings() throws Exception {
        mockMvc.perform(get("/bookings").with(jwt().jwt(j -> j.subject("5").claim("roles", java.util.List.of("ROLE_USER"))).authorities(new SimpleGrantedAuthority("ROLE_USER"))))
                .andExpect(status().isForbidden());
    }

    @Test
    void bookingRequestIsValidated() throws Exception {
        mockMvc.perform(post("/bookings").contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"roomId":10,"checkIn":"2000-01-01","numberOfGuests":0}""")
                        .with(jwt().jwt(j -> j.subject("5").claim("roles", java.util.List.of("ROLE_USER"))).authorities(new SimpleGrantedAuthority("ROLE_USER"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.validationErrors.checkIn").exists())
                .andExpect(jsonPath("$.validationErrors.checkOut").exists())
                .andExpect(jsonPath("$.validationErrors.numberOfGuests").exists());
        verify(bookingService, never()).createBooking(any(), any());
    }

    @Test
    void validUserBookingIsAccepted() throws Exception {
        mockMvc.perform(post("/bookings").contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"roomId":10,"checkIn":"2030-09-20","checkOut":"2030-09-23","numberOfGuests":2}""")
                        .with(jwt().jwt(j -> j.subject("5").claim("roles", java.util.List.of("ROLE_USER"))).authorities(new SimpleGrantedAuthority("ROLE_USER"))))
                .andExpect(status().isCreated());
    }

    @Test
    void gateCloseNeedsTheServiceKey() throws Exception {
        mockMvc.perform(post("/internal/users/5/deletion-gate/close")).andExpect(status().isForbidden());
        mockMvc.perform(post("/internal/users/5/deletion-gate/close").header("X-Internal-Api-Key", "wrong"))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/internal/users/5/deletion-gate/close")
                        .with(jwt().jwt(j -> j.subject("900").claim("roles", java.util.List.of("ROLE_ADMIN")))
                                .authorities(new SimpleGrantedAuthority("ROLE_ADMIN"))))
                .andExpect(status().isForbidden());
        org.mockito.Mockito.verifyNoInteractions(gateService);
    }

    @Test
    void gateCloseWithTheServiceKeyReturnsTheOutcome() throws Exception {
        org.mockito.Mockito.when(gateService.closeIfNoOpenBookings(5L)).thenReturn(new com.grandvista.bookingservice.service
                .UserDeletionGateService.Result(com.grandvista.bookingservice.service.UserDeletionGateService.Outcome.BLOCKED, 2));
        mockMvc.perform(post("/internal/users/5/deletion-gate/close").header("X-Internal-Api-Key", "test-internal-key"))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.status").value("BLOCKED"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.openBookings").value(2));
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
                new com.grandvista.bookingservice.security.AccountStatus(true, false, "ROLE_USER", 1)); // the password was changed once
        mockMvc.perform(get("/bookings/my").with(jwt().jwt(j -> j.subject("5").claim("roles", java.util.List.of("ROLE_USER")).claim("sv", 0))
                        .authorities(new SimpleGrantedAuthority("ROLE_USER"))))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.message").value("Your password was changed, please sign in again"));
        mockMvc.perform(get("/bookings/my").with(jwt().jwt(j -> j.subject("5").claim("roles", java.util.List.of("ROLE_USER")).claim("sv", 1))
                        .authorities(new SimpleGrantedAuthority("ROLE_USER"))))
                .andExpect(result -> org.junit.jupiter.api.Assertions.assertNotEquals(401, result.getResponse().getStatus()));
    }
}
