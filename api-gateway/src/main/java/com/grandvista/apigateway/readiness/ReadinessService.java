package com.grandvista.apigateway.readiness;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cloud.client.ServiceInstance;
import org.springframework.cloud.client.discovery.ReactiveDiscoveryClient;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * "Can the gateway route to the business services right now?" Used by the web app's startup screen.
 * <ul>
 *   <li>Fixed allow-list of four Eureka service ids; nothing in a request can add or change a target (no SSRF).</li>
 *   <li>A service counts as ready only when Eureka lists an instance (the same list the gateway's load balancer
 *       routes with) AND that instance's own /actuator/health answers 200 with status UP within a short timeout.
 *       An opaque answer, a 401 or a missing instance is "starting", never "up".</li>
 *   <li>The four checks run in parallel; the answer is cached for a few seconds, so many visitors cost one round.</li>
 *   <li>When something is not ready, {@code wake} is called (the existing keep-warm round, itself rate limited).</li>
 *   <li>The answer has only the four names and up/starting: no hosts, versions or errors.</li>
 * </ul>
 */
@Service
public class ReadinessService {

    /** public name -> Eureka service id */
    static final Map<String, String> TARGETS = Map.of(
            "auth", "AUTH-SERVICE", "rooms", "ROOM-SERVICE", "bookings", "BOOKING-SERVICE", "payments", "PAYMENT-SERVICE");
    private static final List<String> ORDER = List.of("auth", "rooms", "bookings", "payments");

    public record Snapshot(boolean ready, Map<String, String> services) { }

    private record Cached(Snapshot snapshot, Instant at) { }

    private final ReactiveDiscoveryClient discovery;
    private final WebClient webClient;
    private final Clock clock;
    private final Duration cacheTtl;
    private final Duration checkTimeout;
    private final Consumer<Void> wake;
    private final AtomicReference<Mono<Snapshot>> inFlight = new AtomicReference<>();
    private volatile Cached cached;

    @Autowired
    public ReadinessService(ReactiveDiscoveryClient discovery,
                            org.springframework.beans.factory.ObjectProvider<com.grandvista.apigateway.cloud.KeepWarmService> keepWarm) {
        this(discovery, WebClient.create(), Clock.systemUTC(), Duration.ofSeconds(3), Duration.ofSeconds(4),
                v -> keepWarm.ifAvailable(com.grandvista.apigateway.cloud.KeepWarmService::wakeServicesOnDemand));
    }

    ReadinessService(ReactiveDiscoveryClient discovery, WebClient webClient, Clock clock, Duration cacheTtl,
                     Duration checkTimeout, Consumer<Void> wake) {
        this.discovery = discovery;
        this.webClient = webClient;
        this.clock = clock;
        this.cacheTtl = cacheTtl;
        this.checkTimeout = checkTimeout;
        this.wake = wake;
    }

    public Mono<Snapshot> current() {
        Cached c = cached;
        if (c != null && Duration.between(c.at(), clock.instant()).compareTo(cacheTtl) < 0) {
            return Mono.just(c.snapshot());
        }
        // one shared round for concurrent callers
        Mono<Snapshot> round = inFlight.updateAndGet(existing -> existing != null ? existing : checkAll()
                .doOnNext(s -> cached = new Cached(s, clock.instant()))
                .doFinally(sig -> inFlight.set(null))
                .cache());
        return round;
    }

    private Mono<Snapshot> checkAll() {
        return Flux.fromIterable(ORDER)
                .flatMap(name -> isUp(TARGETS.get(name)).map(up -> Map.entry(name, up ? "up" : "starting")))
                .collectMap(Map.Entry::getKey, Map.Entry::getValue)
                .map(result -> {
                    Map<String, String> ordered = new LinkedHashMap<>();
                    ORDER.forEach(n -> ordered.put(n, result.getOrDefault(n, "starting")));
                    boolean ready = ordered.values().stream().allMatch("up"::equals);
                    if (!ready) {
                        wake.accept(null);
                    }
                    return new Snapshot(ready, ordered);
                });
    }

    private Mono<Boolean> isUp(String serviceId) {
        return discovery.getInstances(serviceId).collectList()
                .flatMap(instances -> instances.isEmpty() ? Mono.just(false) : anyHealthy(instances))
                .timeout(checkTimeout, Mono.just(false))
                .onErrorReturn(false);
    }

    private Mono<Boolean> anyHealthy(List<ServiceInstance> instances) {
        return Flux.fromIterable(instances)
                .flatMap(i -> webClient.get().uri(i.getUri().toString() + "/actuator/health")
                        .exchangeToMono(response -> response.statusCode().value() == 200
                                ? response.bodyToMono(Map.class).map(b -> "UP".equals(b.get("status")))
                                : response.releaseBody().thenReturn(false))
                        .onErrorReturn(false))
                .any(Boolean::booleanValue);
    }
}
