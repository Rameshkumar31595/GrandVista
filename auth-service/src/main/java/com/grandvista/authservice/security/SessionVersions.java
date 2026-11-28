package com.grandvista.authservice.security;

import org.springframework.security.oauth2.jwt.Jwt;

/** Reads the session version claim of a token. A token without the claim (issued before the feature) counts as 0. */
final class SessionVersions {

    private SessionVersions() {
    }

    /** @throws IllegalArgumentException when the claim is present but not a whole number */
    static Integer ofToken(Jwt jwt) {
        Object raw = jwt.getClaims().get(JwtTokenProvider.SESSION_VERSION_CLAIM);
        if (raw == null) {
            return 0;
        }
        if (raw instanceof Number n && n.doubleValue() == n.intValue()) {
            return n.intValue();
        }
        throw new IllegalArgumentException("bad session version claim");
    }
}
