package com.grandvista.authservice.entity;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class UserSessionVersionTest {

    @Test
    void newAccountStartsAtVersionZero() {
        assertThat(new User("Asha", "asha@example.com", "hash", Role.ROLE_USER).currentSessionVersion()).isZero();
    }

    @Test
    void settingThePasswordAloneDoesNotTouchTheVersion() {
        // the version only moves through UserRepository#bumpSessionVersion, so a stale entity can never overwrite it
        User u = new User("Asha", "asha@example.com", "hash", Role.ROLE_USER);
        u.setPassword("h2");
        assertThat(u.currentSessionVersion()).isZero();
    }
}
