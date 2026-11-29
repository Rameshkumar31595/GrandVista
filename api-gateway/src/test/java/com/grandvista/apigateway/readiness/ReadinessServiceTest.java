package com.grandvista.apigateway.readiness;

import org.junit.jupiter.api.Test;
import org.springframework.cloud.client.DefaultServiceInstance;
import org.springframework.cloud.client.discovery.ReactiveDiscoveryClient;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

class ReadinessServiceTest {

    static class Clk extends Clock {
        Instant now = Instant.parse("2026-11-29T00:00:00Z");
        @Override public java.time.ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(java.time.ZoneId z) { return this; }
        @Override public Instant instant() { return now; }
    }

    private final Clk clock = new Clk();
    private final Map<String, Boolean> registered = new HashMap<>();   // service id -> has an instance
    private final Map<String, ClientResponse> answers = new HashMap<>(); // instance host -> health answer
    private final List<String> requested = new ArrayList<>();
    private final AtomicInteger wakes = new AtomicInteger();

    private ReactiveDiscoveryClient discovery() {
        ReactiveDiscoveryClient d = org.mockito.Mockito.mock(ReactiveDiscoveryClient.class);
        org.mockito.Mockito.when(d.getInstances(org.mockito.ArgumentMatchers.anyString())).thenAnswer(inv -> {
            String id = inv.getArgument(0);
            return registered.getOrDefault(id, false)
                    ? Flux.just(new DefaultServiceInstance(id, id, id.toLowerCase() + ".local", 80, false))
                    : Flux.empty();
        });
        return d;
    }

    private WebClient web() {
        return WebClient.builder().exchangeFunction(req -> {
            requested.add(req.url().toString());
            ClientResponse r = answers.get(req.url().getHost());
            return r == null ? Mono.error(new java.io.IOException("connection refused")) : Mono.just(r);
        }).build();
    }

    private static ClientResponse json(HttpStatus status, String body) {
        return ClientResponse.create(status).header("Content-Type", MediaType.APPLICATION_JSON_VALUE).body(body).build();
    }

    private ReadinessService service() {
        return new ReadinessService(discovery(), web(), clock, Duration.ofSeconds(3), Duration.ofSeconds(2),
                v -> wakes.incrementAndGet());
    }

    private void allUp() {
        for (String id : ReadinessService.TARGETS.values()) {
            registered.put(id, true);
            answers.put(id.toLowerCase() + ".local", json(HttpStatus.OK, "{\"status\":\"UP\"}"));
        }
    }

    @Test
    void readyOnlyWhenAllFourAreRegisteredAndHealthUp() {
        allUp();
        ReadinessService.Snapshot s = service().current().block();
        assertThat(s.ready()).isTrue();
        assertThat(s.services()).containsOnlyKeys("auth", "rooms", "bookings", "payments").containsValues("up");
        assertThat(wakes.get()).isZero();
    }

    @Test
    void healthAnsweringButNotRegisteredInEurekaIsStillStarting() {
        allUp();
        registered.put("BOOKING-SERVICE", false);
        ReadinessService.Snapshot s = service().current().block();
        assertThat(s.ready()).isFalse();
        assertThat(s.services().get("bookings")).isEqualTo("starting");
        assertThat(s.services().get("auth")).isEqualTo("up");
        assertThat(wakes.get()).isEqualTo(1);
    }

    @Test
    void notUpAnswersNeverCountAsUp() {
        allUp();
        answers.put("auth-service.local", json(HttpStatus.UNAUTHORIZED, "{\"status\":\"UP\"}"));
        answers.put("room-service.local", json(HttpStatus.SERVICE_UNAVAILABLE, "<html>starting</html>"));
        answers.put("booking-service.local", json(HttpStatus.OK, "{\"status\":\"DOWN\"}"));
        answers.remove("payment-service.local"); // connection refused
        ReadinessService.Snapshot s = service().current().block();
        assertThat(s.ready()).isFalse();
        assertThat(s.services().values()).containsOnly("starting");
    }

    @Test
    void targetsAreFixedAndOnlyTheHealthPathIsCalled() {
        allUp();
        service().current().block();
        assertThat(requested).hasSize(4).allMatch(u -> u.endsWith("/actuator/health"));
        assertThat(requested).allMatch(u -> u.contains(".local"));
    }

    @Test
    void answerIsCachedThenRefreshedAfterTheTtl() {
        allUp();
        ReadinessService s = service();
        s.current().block();
        s.current().block();
        assertThat(requested).hasSize(4);
        clock.now = clock.now.plusSeconds(4);
        s.current().block();
        assertThat(requested).hasSize(8);
    }

    @Test
    void concurrentCallersShareOneRound() {
        allUp();
        ReadinessService s = service();
        Mono.zip(s.current(), s.current(), s.current()).block();
        assertThat(requested).hasSize(4);
    }

    @Test
    void serviceThatComesUpIsSeenAfterTheCacheExpires() {
        allUp();
        registered.put("PAYMENT-SERVICE", false);
        ReadinessService s = service();
        assertThat(s.current().block().ready()).isFalse();
        registered.put("PAYMENT-SERVICE", true);
        clock.now = clock.now.plusSeconds(4);
        assertThat(s.current().block().ready()).isTrue();
    }
}
