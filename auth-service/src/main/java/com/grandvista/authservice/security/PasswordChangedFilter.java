package com.grandvista.authservice.security;

import com.grandvista.authservice.entity.User;
import com.grandvista.authservice.repository.UserRepository;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * Refuses a user token issued under an older session version than the account has now (reset by e-mail or changed by
 * an admin). Checked against the database on every request, so it takes effect at once. The other services do
 * the same check through the account-status answer.
 */
public class PasswordChangedFilter extends OncePerRequestFilter {

    private final UserRepository users;
    private final SecurityErrorWriter errorWriter;

    public PasswordChangedFilter(UserRepository users, SecurityErrorWriter errorWriter) {
        this.users = users;
        this.errorWriter = errorWriter;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication instanceof JwtAuthenticationToken jwt) {
            Integer current;
            Integer tokenVersion;
            try {
                current = users.findById(Long.parseLong(jwt.getToken().getSubject()))
                        .map(User::currentSessionVersion).orElse(null);
                tokenVersion = SessionVersions.ofToken(jwt.getToken());
            } catch (RuntimeException ex) {
                errorWriter.write(response, HttpStatus.UNAUTHORIZED, "JWT token is invalid or malformed",
                        request.getRequestURI());
                return;
            }
            // Unknown account: left to the existing handling (deleted-account checks); only a changed password is refused here.
            if (current != null && !current.equals(tokenVersion)) {
                errorWriter.write(response, HttpStatus.UNAUTHORIZED,
                        "Your password was changed, please sign in again", request.getRequestURI());
                return;
            }
        }
        chain.doFilter(request, response);
    }
}
