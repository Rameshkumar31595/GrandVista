package com.grandvista.authservice.dto;

/**
 * Internal answer for the other services: does the account still exist, with which role, and under which
 * session version its tokens are valid. A token carrying another version (password changed since) is refused.
 */
public record AccountStatus(boolean exists, boolean deleted, String role, Integer sessionVersion) {
}
