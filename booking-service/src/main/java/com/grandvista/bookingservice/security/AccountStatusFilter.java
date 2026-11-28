package com.grandvista.bookingservice.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;

/**
 * Checks, on every request that carries a user JWT, that the account still exists and still has the role the
 * token claims. This is what makes deleting a user (or demoting an admin) take effect before the token expires.
 * <ul>
 *   <li>An answer is cached per user for at most {@code ttl} and never used after that. The default ttl is 0 (every
 *       request asks the Auth Service), so a password change signs old tokens out at once.</li>
 *   <li>Requests matching {@code alwaysFresh} skip the cache entirely.</li>
 *   <li>If the Auth Service cannot be asked and there is no fresh answer, the request is refused with 503
 *       (fail closed): a deleted or demoted account is never let through because the check was unavailable.</li>
 *   <li>Requests without a JWT (public catalogue reads, service-to-service calls) are not touched.</li>
 * </ul>
 */
public class AccountStatusFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(AccountStatusFilter.class);
    private static final int MAX_CACHE_ENTRIES = 2000;

    private record Cached(AccountStatus status, long fetchedAtMillis) { }

    private final AuthStatusClient client;
    private final SecurityErrorWriter errorWriter;
    private final Duration ttl;
    private final Predicate<HttpServletRequest> alwaysFresh;
    private final Clock clock;
    private final Map<Long, Cached> cache = new ConcurrentHashMap<>();

    public AccountStatusFilter(AuthStatusClient client, SecurityErrorWriter errorWriter, Duration ttl,
                               Predicate<HttpServletRequest> alwaysFresh, Clock clock) {
        this.client = client;
        this.errorWriter = errorWriter;
        this.ttl = ttl;
        this.alwaysFresh = alwaysFresh;
        this.clock = clock;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return org.springframework.web.util.UrlPathHelper.defaultInstance.getPathWithinApplication(request)
                .startsWith("/internal/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (!(authentication instanceof JwtAuthenticationToken jwtAuthentication)) {
            chain.doFilter(request, response);
            return;
        }
        long userId;
        try {
            userId = Long.parseLong(jwtAuthentication.getToken().getSubject());
        } catch (RuntimeException ex) {
            errorWriter.write(response, HttpStatus.UNAUTHORIZED, "JWT token is invalid or malformed",
                    request.getRequestURI());
            return;
        }
        AccountStatus status;
        try {
            status = statusFor(userId, alwaysFresh.test(request));
        } catch (AccountCheckUnavailableException ex) {
            log.warn("Account check unavailable for user id={}: refusing request {} {}", userId,
                    request.getMethod(), request.getRequestURI());
            errorWriter.write(response, HttpStatus.SERVICE_UNAVAILABLE,
                    "Account check temporarily unavailable, please retry in a moment", request.getRequestURI());
            return;
        }
        if (!status.active()) {
            errorWriter.write(response, HttpStatus.UNAUTHORIZED,
                    "This account no longer exists", request.getRequestURI());
            return;
        }
        List<String> tokenRoles = jwtAuthentication.getToken().getClaimAsStringList("roles");
        if (tokenRoles == null || tokenRoles.size() != 1 || !tokenRoles.get(0).equals(status.role())) {
            errorWriter.write(response, HttpStatus.UNAUTHORIZED,
                    "Your account permissions changed, please sign in again", request.getRequestURI());
            return;
        }
        if (status.sessionVersion() == null) {
            log.warn("Auth Service answered without a session version: refusing request {} {}", request.getMethod(),
                    request.getRequestURI());
            errorWriter.write(response, HttpStatus.SERVICE_UNAVAILABLE,
                    "Account check temporarily unavailable, please retry in a moment", request.getRequestURI());
            return;
        }
        int tokenVersion;
        try {
            tokenVersion = tokenSessionVersion(jwtAuthentication);
        } catch (RuntimeException ex) {
            errorWriter.write(response, HttpStatus.UNAUTHORIZED, "JWT token is invalid or malformed",
                    request.getRequestURI());
            return;
        }
        if (tokenVersion != status.sessionVersion()) {
            errorWriter.write(response, HttpStatus.UNAUTHORIZED,
                    "Your password was changed, please sign in again", request.getRequestURI());
            return;
        }
        chain.doFilter(request, response);
    }

    /** The "sv" claim; a token issued before the feature has none and counts as 0. */
    private static int tokenSessionVersion(JwtAuthenticationToken authentication) {
        Object raw = authentication.getToken().getClaims().get("sv");
        if (raw == null) {
            return 0;
        }
        if (raw instanceof Number n && n.doubleValue() == n.intValue()) {
            return n.intValue();
        }
        throw new IllegalArgumentException("bad session version claim");
    }

    private AccountStatus statusFor(long userId, boolean fresh) {
        long now = clock.millis();
        if (!fresh) {
            Cached cached = cache.get(userId);
            if (cached != null && now - cached.fetchedAtMillis() < ttl.toMillis()) {
                return cached.status();
            }
        }
        AccountStatus status = client.fetch(userId);
        if (cache.size() >= MAX_CACHE_ENTRIES) {
            cache.clear();
        }
        cache.put(userId, new Cached(status, now));
        return status;
    }
}
