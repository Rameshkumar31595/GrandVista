package com.grandvista.bookingservice.security;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;

/** The Auth Service's JSON answer, read the way the status client reads it. */
class AccountStatusJsonTest {

    private final JsonMapper mapper = JsonMapper.builder().build();

    @Test
    void answerWithSessionVersionIsRead() {
        AccountStatus s = mapper.readValue("{\"exists\":true,\"deleted\":false,\"role\":\"ROLE_USER\",\"sessionVersion\":4}",
                AccountStatus.class);
        assertThat(s.sessionVersion()).isEqualTo(4);
        assertThat(s.active()).isTrue();
    }

    @Test
    void answerFromAnOlderAuthServiceHasNoVersionSoItFailsClosedInTheFilter() {
        AccountStatus s = mapper.readValue("{\"exists\":true,\"deleted\":false,\"role\":\"ROLE_USER\"}", AccountStatus.class);
        assertThat(s.sessionVersion()).isNull();
    }
}
