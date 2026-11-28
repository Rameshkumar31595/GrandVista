package com.grandvista.authservice.controller;

import com.grandvista.authservice.config.SecurityConfig;
import com.grandvista.authservice.dto.UserResponse;
import com.grandvista.authservice.entity.Role;
import com.grandvista.authservice.repository.UserRepository;
import com.grandvista.authservice.security.SecurityErrorWriter;
import com.grandvista.authservice.service.AuthService;
import com.grandvista.authservice.service.UserManagementService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = {AuthController.class, UserAdminController.class, InternalUserController.class},
        properties = "grandvista.internal.api-key=test-internal-key")
@Import({SecurityConfig.class, SecurityErrorWriter.class})
class AuthControllerSecurityTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private AuthService authService;
    @MockitoBean
    private UserManagementService userManagementService;
    @MockitoBean
    private UserRepository userRepository;
    @MockitoBean
    private com.grandvista.authservice.verification.EmailVerificationService emailVerification;
    @MockitoBean
    private com.grandvista.authservice.verification.PasswordResetService passwordReset;
    @MockitoBean
    private JwtDecoder jwtDecoder;

    @Test
    void registrationIsPublicAndReturns201() throws Exception {
        when(authService.register(any())).thenReturn(
                new UserResponse(1L, "Asha", "asha@example.com", Role.ROLE_USER, Instant.now()));

        mockMvc.perform(post("/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"Asha","email":"asha@example.com","password":"Secret123"}"""))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.role").value("ROLE_USER"));
    }

    @Test
    void registrationValidatesInput() throws Exception {
        mockMvc.perform(post("/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"","email":"not-an-email","password":"short"}"""))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Request validation failed"))
                .andExpect(jsonPath("$.validationErrors.email").exists())
                .andExpect(jsonPath("$.validationErrors.password").exists())
                .andExpect(jsonPath("$.validationErrors.name").exists());
        verify(authService, never()).register(any());
    }

    @Test
    void registrationIgnoresInjectedRoleField() throws Exception {
        when(authService.register(any())).thenReturn(
                new UserResponse(2L, "Mallory", "m@example.com", Role.ROLE_USER, Instant.now()));

        mockMvc.perform(post("/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"Mallory","email":"m@example.com","password":"Secret123","role":"ROLE_ADMIN"}"""))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.role").value("ROLE_USER"));
    }

    @Test
    void meWithoutTokenReturns401Json() throws Exception {
        mockMvc.perform(get("/auth/me"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("WWW-Authenticate", "Bearer"))
                .andExpect(jsonPath("$.status").value(401))
                .andExpect(jsonPath("$.path").value("/auth/me"));
    }

    @Test
    void userRoleCannotListUsers() throws Exception {
        mockMvc.perform(get("/auth/users")
                        .with(jwt().jwt(j -> j.subject("5")).authorities(new SimpleGrantedAuthority("ROLE_USER"))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.status").value(403));
    }

    @Test
    void adminRoleCanListUsers() throws Exception {
        when(userManagementService.listUsers()).thenReturn(List.of());

        mockMvc.perform(get("/auth/users")
                        .with(jwt().jwt(j -> j.subject("1")).authorities(new SimpleGrantedAuthority("ROLE_ADMIN"))))
                .andExpect(status().isOk());
    }

    @Test
    void passwordResetEndpointsArePublicButStillValidated() throws Exception {
        when(passwordReset.requestCode("a@example.com")).thenReturn(
                new com.grandvista.authservice.dto.CodeSentResponse("If an account exists for this email, a reset code has been sent", 600, 60));
        mockMvc.perform(post("/auth/password/forgot").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"a@example.com\"}"))
                .andExpect(status().isOk());
        mockMvc.perform(post("/auth/password/forgot").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"nope\"}"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(post("/auth/password/reset").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"a@example.com\",\"code\":\"123456\",\"newPassword\":\"NewPass456\"}"))
                .andExpect(status().isOk());
        mockMvc.perform(post("/auth/password/reset").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"a@example.com\",\"code\":\"123456\",\"newPassword\":\"weak\"}"))
                .andExpect(status().isBadRequest());
        // wrong HTTP method is not an open door
        mockMvc.perform(get("/auth/password/reset")).andExpect(status().is4xxClientError());
    }

    @Test
    void signupVerificationEndpointsArePublic() throws Exception {
        when(emailVerification.isRequired()).thenReturn(true);
        when(emailVerification.isAvailable()).thenReturn(false);
        mockMvc.perform(get("/auth/register/config"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.emailVerificationRequired").value(true))
                .andExpect(jsonPath("$.emailVerificationAvailable").value(false));
        when(emailVerification.sendCode("a@example.com")).thenReturn(
                new com.grandvista.authservice.dto.CodeSentResponse("Verification code sent", 600, 60));
        mockMvc.perform(post("/auth/register/send-code").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"a@example.com\"}"))
                .andExpect(status().isOk());
        mockMvc.perform(post("/auth/register/verify-code").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"a@example.com\",\"code\":\"12\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void accountStatusNeedsTheServiceKey() throws Exception {
        mockMvc.perform(get("/internal/users/5/status")).andExpect(status().isForbidden());
        mockMvc.perform(get("/internal/users/5/status").header("X-Internal-Api-Key", "wrong"))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/internal/users/5/status")
                        .with(jwt().jwt(j -> j.subject("1")).authorities(new SimpleGrantedAuthority("ROLE_ADMIN"))))
                .andExpect(status().isForbidden());
    }

    @Test
    void accountStatusWithTheServiceKeyReportsExistenceAndRole() throws Exception {
        com.grandvista.authservice.entity.User user = org.mockito.Mockito.mock(com.grandvista.authservice.entity.User.class);
        when(user.isDeleted()).thenReturn(false);
        when(user.getRole()).thenReturn(Role.ROLE_USER);
        when(userRepository.findById(5L)).thenReturn(java.util.Optional.of(user));
        when(userRepository.findById(6L)).thenReturn(java.util.Optional.empty());
        mockMvc.perform(get("/internal/users/5/status").header("X-Internal-Api-Key", "test-internal-key"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.exists").value(true))
                .andExpect(jsonPath("$.deleted").value(false)).andExpect(jsonPath("$.role").value("ROLE_USER"));
        mockMvc.perform(get("/internal/users/6/status").header("X-Internal-Api-Key", "test-internal-key"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.exists").value(false));
    }

    @Test
    void onlyAdminsCanDeleteUsers() throws Exception {
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete("/auth/users/5"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete("/auth/users/5")
                        .with(jwt().jwt(j -> j.subject("7")).authorities(new SimpleGrantedAuthority("ROLE_USER"))))
                .andExpect(status().isForbidden());
        verify(userManagementService, never()).deleteUser(any(), any());
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete("/auth/users/5")
                        .with(jwt().jwt(j -> j.subject("1")).authorities(new SimpleGrantedAuthority("ROLE_ADMIN"))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.deleted").value(true));
        verify(userManagementService).deleteUser(5L, 1L);
    }
}
