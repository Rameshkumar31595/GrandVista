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

    // ---------------------------------------------------------------- password change invalidates old tokens

    /** Signs in with a token carrying session version {@code sv} (null = a legacy token without the claim). */
    private void signedInWithVersion(String subject, String role, Integer sv) {
        Jwt.Builder builder = Jwt.withTokenValue("t").header("alg", "HS256").subject(subject)
                .claim("roles", List.of(role)).issuedAt(clock.now).expiresAt(clock.now.plusSeconds(3600));
        if (sv != null) {
            builder.claim("sv", sv);
        }
        SecurityContextHolder.getContext().setAuthentication(
                new JwtAuthenticationToken(builder.build(), List.of(new SimpleGrantedAuthority(role))));
    }

    private AccountStatusFilter immediateFilter() {
        // the production default: ttl 0, every request asks the Auth Service
        return new AccountStatusFilter(client, writer, Duration.ZERO, r -> false, clock);
    }

    private MockHttpServletResponse runWith(AccountStatusFilter f, String uri) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", uri);
        request.setRequestURI(uri);
        MockHttpServletResponse response = new MockHttpServletResponse();
        f.doFilter(request, response, chain);
        return response;
    }

    @Test
    void tokenWithOlderSessionVersionIsRefused() throws Exception {
        signedInWithVersion("5", "ROLE_USER", 0);
        when(client.fetch(5L)).thenReturn(new AccountStatus(true, false, "ROLE_USER", 1));
        runWith(immediateFilter(), "/bookings/my");
        verify(chain, never()).doFilter(any(), any());
        verify(writer).write(any(), eq(HttpStatus.UNAUTHORIZED), eq("Your password was changed, please sign in again"), anyString());
    }

    @Test
    void tokenWithCurrentVersionIsAcceptedEvenInTheSameSecondAsTheReset() throws Exception {
        when(client.fetch(5L)).thenReturn(new AccountStatus(true, false, "ROLE_USER", 3));
        signedInWithVersion("5", "ROLE_USER", 3);
        runWith(immediateFilter(), "/bookings/my");
        verify(chain).doFilter(any(), any());
        verify(writer, never()).write(any(), any(), anyString(), anyString());
    }

    @Test
    void tokenWithNewerVersionThanTheAccountIsRefusedToo() throws Exception {
        signedInWithVersion("5", "ROLE_USER", 2);
        when(client.fetch(5L)).thenReturn(new AccountStatus(true, false, "ROLE_USER", 1));
        runWith(immediateFilter(), "/bookings/my");
        verify(chain, never()).doFilter(any(), any());
    }

    @Test
    void legacyTokenWithoutTheClaimCountsAsVersionZero() throws Exception {
        when(client.fetch(5L)).thenReturn(new AccountStatus(true, false, "ROLE_USER", 0));
        signedInWithVersion("5", "ROLE_USER", null);
        runWith(immediateFilter(), "/bookings/my");
        verify(chain, times(1)).doFilter(any(), any());
        // once the password changed, the same legacy token is refused
        when(client.fetch(5L)).thenReturn(new AccountStatus(true, false, "ROLE_USER", 1));
        signedInWithVersion("5", "ROLE_USER", null);
        runWith(immediateFilter(), "/bookings/my");
        verify(chain, times(1)).doFilter(any(), any());
    }

    @Test
    void malformedVersionClaimIsRefused() throws Exception {
        Jwt jwt = Jwt.withTokenValue("t").header("alg", "HS256").subject("5").claim("roles", List.of("ROLE_USER"))
                .claim("sv", "abc").issuedAt(clock.now).expiresAt(clock.now.plusSeconds(3600)).build();
        SecurityContextHolder.getContext().setAuthentication(
                new JwtAuthenticationToken(jwt, List.of(new SimpleGrantedAuthority("ROLE_USER"))));
        when(client.fetch(5L)).thenReturn(new AccountStatus(true, false, "ROLE_USER", 0));
        runWith(immediateFilter(), "/bookings/my");
        verify(chain, never()).doFilter(any(), any());
        verify(writer).write(any(), eq(HttpStatus.UNAUTHORIZED), eq("JWT token is invalid or malformed"), anyString());
    }

    @Test
    void answerWithoutSessionVersionFailsClosed() throws Exception {
        signedInWithVersion("5", "ROLE_USER", 0);
        when(client.fetch(5L)).thenReturn(new AccountStatus(true, false, "ROLE_USER", null));
        runWith(immediateFilter(), "/bookings/my");
        verify(chain, never()).doFilter(any(), any());
        verify(writer).write(any(), eq(HttpStatus.SERVICE_UNAVAILABLE), anyString(), anyString());
    }

    @Test
    void resetTakesEffectOnTheVeryNextRequestWithDefaultTtl() throws Exception {
        AccountStatusFilter f = immediateFilter();
        when(client.fetch(5L)).thenReturn(new AccountStatus(true, false, "ROLE_USER", 0));
        signedInWithVersion("5", "ROLE_USER", 0);
        runWith(f, "/bookings/my");
        verify(chain, times(1)).doFilter(any(), any());
        when(client.fetch(5L)).thenReturn(new AccountStatus(true, false, "ROLE_USER", 1)); // password reset
        signedInWithVersion("5", "ROLE_USER", 0);
        runWith(f, "/bookings/my");
        verify(chain, times(1)).doFilter(any(), any());
        verify(client, times(2)).fetch(5L);
    }

    @Test
    void concurrentRequestsWithOldTokenAreAllRefusedAndNewTokenAllPass() throws Exception {
        when(client.fetch(5L)).thenReturn(new AccountStatus(true, false, "ROLE_USER", 1));
        AccountStatusFilter f = immediateFilter();
        int threads = 40;
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(threads);
        java.util.concurrent.CountDownLatch start = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.atomic.AtomicInteger oldPassed = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.atomic.AtomicInteger newPassed = new java.util.concurrent.atomic.AtomicInteger();
        java.util.List<java.util.concurrent.Future<?>> futures = new java.util.ArrayList<>();
        for (int i = 0; i < threads; i++) {
            final boolean useOld = i % 2 == 0;
            futures.add(pool.submit(() -> {
                try {
                    FilterChain local = (rq, rs) -> (useOld ? oldPassed : newPassed).incrementAndGet();
                    Jwt jwt = Jwt.withTokenValue("t").header("alg", "HS256").subject("5").claim("roles", List.of("ROLE_USER"))
                            .claim("sv", useOld ? 0 : 1).issuedAt(clock.now).expiresAt(clock.now.plusSeconds(3600)).build();
                    SecurityContextHolder.getContext().setAuthentication(
                            new JwtAuthenticationToken(jwt, List.of(new SimpleGrantedAuthority("ROLE_USER"))));
                    MockHttpServletRequest rq = new MockHttpServletRequest("GET", "/bookings/my");
                    rq.setRequestURI("/bookings/my");
                    start.await();
                    f.doFilter(rq, new MockHttpServletResponse(), local);
                } catch (Exception e) {
                    throw new RuntimeException(e);
                } finally {
                    SecurityContextHolder.clearContext();
                }
            }));
        }
        start.countDown();
        for (java.util.concurrent.Future<?> fu : futures) {
            fu.get(10, java.util.concurrent.TimeUnit.SECONDS);
        }
        pool.shutdownNow();
        org.junit.jupiter.api.Assertions.assertEquals(0, oldPassed.get());
        org.junit.jupiter.api.Assertions.assertEquals(threads / 2, newPassed.get());
    }
}
