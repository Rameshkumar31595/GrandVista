package com.grandvista.bookingservice.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AccountStatusFilterTest {

    private final AuthStatusClient client = mock(AuthStatusClient.class);
    private final SecurityErrorWriter writer = mock(SecurityErrorWriter.class);
    private final FilterChain chain = mock(FilterChain.class);
    private final MutableClock clock = new MutableClock();
    private AccountStatusFilter filter;

    static class MutableClock extends Clock {
        Instant now = Instant.parse("2026-11-28T10:00:00Z");
        @Override public java.time.ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(java.time.ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }

    @BeforeEach
    void setUp() {
        Predicate<HttpServletRequest> fresh = r -> "POST".equals(r.getMethod()) && "/bookings".equals(r.getRequestURI());
        filter = new AccountStatusFilter(client, writer, Duration.ofSeconds(30), fresh, clock);
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    private void signedIn(String subject, String role) {
        Jwt jwt = Jwt.withTokenValue("t").header("alg", "HS256").subject(subject).claim("roles", List.of(role))
                .issuedAt(clock.now).expiresAt(clock.now.plusSeconds(3600)).build();
        SecurityContextHolder.getContext().setAuthentication(
                new JwtAuthenticationToken(jwt, List.of(new SimpleGrantedAuthority(role))));
    }

    private MockHttpServletResponse run(String method, String uri) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest(method, uri);
        request.setRequestURI(uri);
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, chain);
        return response;
    }

    @Test
    void activeAccountWithMatchingRolePasses() throws Exception {
        signedIn("5", "ROLE_USER");
        when(client.fetch(5L)).thenReturn(new AccountStatus(true, false, "ROLE_USER"));
        run("GET", "/bookings/my");
        verify(chain).doFilter(any(), any());
        verify(writer, never()).write(any(), any(), anyString(), anyString());
    }

    @Test
    void deletedAccountGets401AndChainIsNotCalled() throws Exception {
        signedIn("5", "ROLE_USER");
        when(client.fetch(5L)).thenReturn(new AccountStatus(true, true, "ROLE_USER"));
        run("GET", "/bookings/my");
        verify(writer).write(any(), eq(HttpStatus.UNAUTHORIZED), anyString(), anyString());
        verify(chain, never()).doFilter(any(), any());
    }

    @Test
    void missingAccountGets401() throws Exception {
        signedIn("5", "ROLE_USER");
        when(client.fetch(5L)).thenReturn(new AccountStatus(false, false, null));
        run("GET", "/bookings/my");
        verify(writer).write(any(), eq(HttpStatus.UNAUTHORIZED), anyString(), anyString());
        verify(chain, never()).doFilter(any(), any());
    }

    @Test
    void demotedAdminWithOldAdminTokenGets401() throws Exception {
        signedIn("9", "ROLE_ADMIN");
        when(client.fetch(9L)).thenReturn(new AccountStatus(true, false, "ROLE_USER"));
        run("GET", "/bookings");
        verify(writer).write(any(), eq(HttpStatus.UNAUTHORIZED), anyString(), anyString());
        verify(chain, never()).doFilter(any(), any());
    }

    @Test
    void authServiceDownFailsClosedWith503AndIsNotCached() throws Exception {
        signedIn("5", "ROLE_USER");
        when(client.fetch(5L)).thenThrow(new AccountCheckUnavailableException("down", null));
        run("GET", "/bookings/my");
        run("GET", "/bookings/my");
        verify(writer, times(2)).write(any(), eq(HttpStatus.SERVICE_UNAVAILABLE), anyString(), anyString());
        verify(client, times(2)).fetch(5L);
        verify(chain, never()).doFilter(any(), any());
    }

    @Test
    void answerIsCachedWithinTtlThenRefetched() throws Exception {
        signedIn("5", "ROLE_USER");
        when(client.fetch(5L)).thenReturn(new AccountStatus(true, false, "ROLE_USER"));
        run("GET", "/bookings/my");
        clock.now = clock.now.plusSeconds(29);
        run("GET", "/bookings/my");
        verify(client, times(1)).fetch(5L);
        clock.now = clock.now.plusSeconds(2);
        run("GET", "/bookings/my");
        verify(client, times(2)).fetch(5L);
    }

    @Test
    void staleCacheIsNeverUsedWhenAuthIsDownAfterTtl() throws Exception {
        signedIn("5", "ROLE_USER");
        when(client.fetch(5L)).thenReturn(new AccountStatus(true, false, "ROLE_USER"));
        run("GET", "/bookings/my");
        clock.now = clock.now.plusSeconds(31);
        when(client.fetch(5L)).thenThrow(new AccountCheckUnavailableException("down", null));
        run("GET", "/bookings/my");
        verify(writer).write(any(), eq(HttpStatus.SERVICE_UNAVAILABLE), anyString(), anyString());
        verify(chain, times(1)).doFilter(any(), any());
    }

    @Test
    void alwaysFreshRequestsBypassTheCache() throws Exception {
        signedIn("5", "ROLE_USER");
        when(client.fetch(5L)).thenReturn(new AccountStatus(true, false, "ROLE_USER"));
        run("GET", "/bookings/my");
        run("POST", "/bookings");
        run("POST", "/bookings");
        verify(client, times(3)).fetch(5L);
    }

    @Test
    void freshCheckSeesDeletionInsideTheCacheWindow() throws Exception {
        signedIn("5", "ROLE_USER");
        when(client.fetch(5L)).thenReturn(new AccountStatus(true, false, "ROLE_USER"));
        run("GET", "/bookings/my");
        when(client.fetch(5L)).thenReturn(new AccountStatus(true, true, "ROLE_USER"));
        run("POST", "/bookings");
        verify(writer).write(any(), eq(HttpStatus.UNAUTHORIZED), anyString(), anyString());
        verify(chain, times(1)).doFilter(any(), any());
    }

    @Test
    void requestsWithoutJwtAreNotChecked() throws Exception {
        run("GET", "/rooms");
        verify(chain).doFilter(any(), any());
        verify(client, never()).fetch(any(Long.class));
    }

    @Test
    void internalPathsAreSkipped() throws Exception {
        signedIn("5", "ROLE_USER");
        run("POST", "/internal/users/5/deletion-gate/close");
        verify(chain).doFilter(any(), any());
        verify(client, never()).fetch(any(Long.class));
    }

    @Test
    void tokenWithoutNumericSubjectIsRejected() throws Exception {
        signedIn("abc", "ROLE_USER");
        run("GET", "/bookings/my");
        verify(writer).write(any(), eq(HttpStatus.UNAUTHORIZED), anyString(), anyString());
        verify(chain, never()).doFilter(any(), any());
    }
}
