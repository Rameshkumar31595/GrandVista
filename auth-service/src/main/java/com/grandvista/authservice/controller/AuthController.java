package com.grandvista.authservice.controller;

import com.grandvista.authservice.dto.AuthResponse;
import com.grandvista.authservice.dto.CodeSentResponse;
import com.grandvista.authservice.dto.SendCodeRequest;
import com.grandvista.authservice.dto.VerificationTokenResponse;
import com.grandvista.authservice.dto.VerifyCodeRequest;
import com.grandvista.authservice.dto.ForgotPasswordRequest;
import com.grandvista.authservice.dto.ResetPasswordRequest;
import com.grandvista.authservice.verification.EmailVerificationService;
import com.grandvista.authservice.verification.PasswordResetService;
import java.util.Map;
import com.grandvista.authservice.dto.LoginRequest;
import com.grandvista.authservice.dto.RegisterRequest;
import com.grandvista.authservice.dto.UserResponse;
import com.grandvista.authservice.service.AuthService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/auth")
@Tag(name = "Authentication")
public class AuthController {

    private final AuthService authService;
    private final EmailVerificationService emailVerification;
    private final PasswordResetService passwordReset;

    public AuthController(AuthService authService, EmailVerificationService emailVerification,
                          PasswordResetService passwordReset) {
        this.authService = authService;
        this.emailVerification = emailVerification;
        this.passwordReset = passwordReset;
    }

    @GetMapping("/register/config")
    @Operation(summary = "Does sign-up need e-mail verification, and is it available right now?")
    public Map<String, Boolean> registrationConfig() {
        return Map.of("emailVerificationRequired", emailVerification.isRequired(),
                "emailVerificationAvailable", emailVerification.isAvailable());
    }

    @PostMapping("/register/send-code")
    @Operation(summary = "Step 1: e-mail a 6-digit code to the address being registered")
    public CodeSentResponse sendCode(@Valid @RequestBody SendCodeRequest request) {
        return emailVerification.sendCode(request.email());
    }

    @PostMapping("/register/verify-code")
    @Operation(summary = "Step 2: check the code; returns a single-use token to send with the registration")
    public VerificationTokenResponse verifyCode(@Valid @RequestBody VerifyCodeRequest request) {
        return emailVerification.verifyCode(request.email(), request.code());
    }

    @PostMapping("/register")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Register a new customer account (always ROLE_USER)")
    public UserResponse register(@Valid @RequestBody RegisterRequest request) {
        return authService.register(request);
    }

    @PostMapping("/password/forgot")
    @Operation(summary = "Forgot password, step 1: e-mail a 6-digit reset code (same answer whether or not the address has an account)")
    public CodeSentResponse forgotPassword(@Valid @RequestBody ForgotPasswordRequest request) {
        return passwordReset.requestCode(request.email());
    }

    @PostMapping("/password/reset")
    @Operation(summary = "Forgot password, step 2: set a new password using the e-mailed code")
    public Map<String, String> resetPassword(@Valid @RequestBody ResetPasswordRequest request) {
        passwordReset.resetPassword(request.email(), request.code(), request.newPassword());
        return Map.of("message", "Password updated. You can now log in with your new password.");
    }

    @PostMapping("/login")
    @Operation(summary = "Log in and receive a JWT access token")
    public AuthResponse login(@Valid @RequestBody LoginRequest request) {
        return authService.login(request);
    }

    @GetMapping("/me")
    @Operation(summary = "Profile of the currently authenticated user")
    public UserResponse me(@AuthenticationPrincipal Jwt jwt) {
        return authService.getCurrentUser(Long.valueOf(jwt.getSubject()));
    }
}
