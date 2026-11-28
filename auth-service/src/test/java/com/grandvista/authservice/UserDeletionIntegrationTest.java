package com.grandvista.authservice;

import com.grandvista.authservice.client.BookingGate;
import com.grandvista.authservice.client.BookingGateUnavailableException;
import com.grandvista.authservice.entity.Role;
import com.grandvista.authservice.entity.User;
import com.grandvista.authservice.repository.UserRepository;
import com.grandvista.authservice.verification.EmailVerification;
import com.grandvista.authservice.verification.EmailVerificationRepository;
import com.grandvista.authservice.verification.VerificationMailer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Whole auth service, real HTTP/security and database transactions. H2 by default; set GV_PG_URL (and GV_PG_USER)
 * to run the same flow on PostgreSQL. The booking service is the only thing faked.
 */
@SpringBootTest(properties = {
        "grandvista.jwt.secret=MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWYtYXV0aC10ZXN0",
        "grandvista.internal.api-key=test-internal-key",
        "spring.datasource.url=${GV_PG_URL:jdbc:h2:mem:user-deletion;DB_CLOSE_DELAY=-1}",
        "spring.datasource.username=${GV_PG_USER:sa}",
        "spring.datasource.password=${GV_PG_PASSWORD:}",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "eureka.client.enabled=false"
})
@AutoConfigureMockMvc
class UserDeletionIntegrationTest {

    static class FakeMailer implements VerificationMailer {
        final List<String> deletedNotices = new ArrayList<>();
        @Override public boolean isConfigured() { return true; }
        @Override public void sendCode(String toEmail, String code, Duration validFor) { }
        @Override public void sendAccountDeleted(String toEmail) { deletedNotices.add(toEmail); }
        @Override public void sendPasswordResetCode(String toEmail, String code, Duration validFor) { }
    }

    @TestConfiguration
    static class Config {
        @Bean
        @Primary
        FakeMailer fakeMailer() {
            return new FakeMailer();
        }
    }

    @Autowired private MockMvc mockMvc;
    @Autowired private UserRepository users;
    @Autowired private EmailVerificationRepository verifications;
    @Autowired private PasswordEncoder encoder;
    @Autowired private FakeMailer mailer;
    @Autowired private ObjectMapper mapper;
    @MockitoBean private BookingGate bookingGate;

    private String token(String email) throws Exception {
        String body = mockMvc.perform(post("/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\",\"password\":\"Secret123\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return mapper.readTree(body).get("accessToken").asString();
    }

    private User account(String name, String email, Role role) {
        return users.save(new User(name, email, encoder.encode("Secret123"), role));
    }

    @Test
    void hardDeleteRemovesAccountAndVerificationRowFreesTheEmailAndNotifiesOnce() throws Exception {
        account("Boss", "del.admin@example.com", Role.ROLE_ADMIN);
        User guest = account("Guest", "del.guest@example.com", Role.ROLE_USER);
        verifications.save(new EmailVerification("del.guest@example.com"));
        String adminToken = token("del.admin@example.com");
        String guestToken = token("del.guest@example.com");
        when(bookingGate.closeIfNoOpenBookings(anyLong())).thenReturn(new BookingGate.GateResult(true, 0));

        mockMvc.perform(delete("/auth/users/" + guest.getId()).header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk()).andExpect(jsonPath("$.deleted").value(true))
                .andExpect(jsonPath("$.emailNotified").value(true));

        assertThat(users.existsByEmail("del.guest@example.com")).isFalse();
        assertThat(verifications.findByEmail("del.guest@example.com")).isEmpty();
        assertThat(mailer.deletedNotices).containsExactly("del.guest@example.com");
        mockMvc.perform(get("/auth/me").header("Authorization", "Bearer " + guestToken))
                .andExpect(status().is4xxClientError());
        mockMvc.perform(post("/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"del.guest@example.com\",\"password\":\"Secret123\"}"))
                .andExpect(status().isUnauthorized());
        // a repeated delete finds nothing, mails nobody
        mockMvc.perform(delete("/auth/users/" + guest.getId()).header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isNotFound());
        assertThat(mailer.deletedNotices).hasSize(1);
        // the email is free again
        mockMvc.perform(post("/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Guest Again\",\"email\":\"del.guest@example.com\",\"password\":\"Secret123\"}"))
                .andExpect(status().isCreated());
    }

    @Test
    void openBookingsRefuseAndRestoreThenUnavailableGateLeavesItPendingAndRepeatFinishes() throws Exception {
        account("Boss2", "del2.admin@example.com", Role.ROLE_ADMIN);
        User guest = account("Guest2", "del2.guest@example.com", Role.ROLE_USER);
        String adminToken = token("del2.admin@example.com");
        String auth = "Bearer " + adminToken;

        when(bookingGate.closeIfNoOpenBookings(guest.getId())).thenReturn(new BookingGate.GateResult(false, 2));
        mockMvc.perform(delete("/auth/users/" + guest.getId()).header("Authorization", auth))
                .andExpect(status().isConflict());
        assertThat(users.findById(guest.getId())).get().extracting(User::isDeleted).isEqualTo(false);
        token("del2.guest@example.com"); // can still sign in

        when(bookingGate.closeIfNoOpenBookings(guest.getId()))
                .thenThrow(new BookingGateUnavailableException("timeout", null));
        mockMvc.perform(delete("/auth/users/" + guest.getId()).header("Authorization", auth))
                .andExpect(status().isServiceUnavailable());
        assertThat(users.findById(guest.getId())).get().extracting(User::isDeleted).isEqualTo(true);
        mockMvc.perform(post("/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"del2.guest@example.com\",\"password\":\"Secret123\"}"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/auth/users").header("Authorization", auth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.email=='del2.guest@example.com')].deletedAt").isNotEmpty());
        assertThat(mailer.deletedNotices).doesNotContain("del2.guest@example.com");

        org.mockito.Mockito.doReturn(new BookingGate.GateResult(true, 0)).when(bookingGate).closeIfNoOpenBookings(guest.getId());
        mockMvc.perform(delete("/auth/users/" + guest.getId()).header("Authorization", auth))
                .andExpect(status().isOk());
        assertThat(users.existsByEmail("del2.guest@example.com")).isFalse();
        assertThat(mailer.deletedNotices).containsOnlyOnce("del2.guest@example.com");
    }

    @Test
    void adminAndSelfCannotBeDeletedAndNonAdminsCannotDelete() throws Exception {
        User boss = account("Boss3", "del3.admin@example.com", Role.ROLE_ADMIN);
        User other = account("Boss4", "del4.admin@example.com", Role.ROLE_ADMIN);
        User guest = account("Guest3", "del3.guest@example.com", Role.ROLE_USER);
        String adminAuth = "Bearer " + token("del3.admin@example.com");
        String guestAuth = "Bearer " + token("del3.guest@example.com");
        mockMvc.perform(delete("/auth/users/" + boss.getId()).header("Authorization", adminAuth))
                .andExpect(status().is4xxClientError());
        mockMvc.perform(delete("/auth/users/" + other.getId()).header("Authorization", adminAuth))
                .andExpect(status().is4xxClientError());
        mockMvc.perform(delete("/auth/users/" + other.getId()).header("Authorization", guestAuth))
                .andExpect(status().isForbidden());
        assertThat(users.existsById(boss.getId())).isTrue();
        assertThat(users.existsById(other.getId())).isTrue();
        assertThat(users.existsById(guest.getId())).isTrue();
        org.mockito.Mockito.verifyNoInteractions(bookingGate);
    }
}
