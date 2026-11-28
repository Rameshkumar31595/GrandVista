package com.grandvista.authservice.dto;

/** Internal answer for the other services: does the account still exist and with which role. */
public record AccountStatus(boolean exists, boolean deleted, String role) {
}
