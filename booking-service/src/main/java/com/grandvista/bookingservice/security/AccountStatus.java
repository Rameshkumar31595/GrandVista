package com.grandvista.bookingservice.security;

/** Answer of the Auth Service's internal account check: does the user still exist, and with which current role. */
public record AccountStatus(boolean exists, boolean deleted, String role) {

    public boolean active() {
        return exists && !deleted;
    }
}
