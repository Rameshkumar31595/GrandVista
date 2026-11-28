package com.grandvista.authservice.client;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.client.loadbalancer.DeferringLoadBalancerInterceptor;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.net.http.HttpClient;
import java.time.Duration;

/** Asks the Booking Service (by Eureka name, with the internal API key) to close a user's booking gate. */
@Component
public class BookingGateClient implements BookingGate {

    private final RestClient restClient;
    private final String internalApiKey;

    public BookingGateClient(DeferringLoadBalancerInterceptor loadBalancerInterceptor,
                             @Value("${grandvista.clients.booking-service-url:http://BOOKING-SERVICE}") String url,
                             @Value("${grandvista.internal.api-key}") String internalApiKey,
                             @Value("${grandvista.clients.booking-connect-timeout:3s}") Duration connectTimeout,
                             @Value("${grandvista.clients.booking-read-timeout:15s}") Duration readTimeout) {
        HttpClient httpClient = HttpClient.newBuilder().connectTimeout(connectTimeout).build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(readTimeout);
        this.restClient = RestClient.builder().baseUrl(url).requestFactory(requestFactory)
                .requestInterceptor(loadBalancerInterceptor).build();
        this.internalApiKey = internalApiKey;
    }

    private record GateAnswer(String status, long openBookings) { }

    @Override
    public GateResult closeIfNoOpenBookings(long userId) {
        try {
            GateAnswer answer = restClient.post()
                    .uri("/internal/users/{id}/deletion-gate/close", userId)
                    .header("X-Internal-Api-Key", internalApiKey)
                    .retrieve()
                    .body(GateAnswer.class);
            if (answer == null || answer.status() == null) {
                throw new BookingGateUnavailableException("Empty answer from the Booking Service", null);
            }
            return switch (answer.status()) {
                case "CLOSED" -> new GateResult(true, 0);
                case "BLOCKED" -> new GateResult(false, answer.openBookings());
                default -> throw new BookingGateUnavailableException("Unexpected answer: " + answer.status(), null);
            };
        } catch (BookingGateUnavailableException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            throw new BookingGateUnavailableException("Booking Service could not be reached", ex);
        }
    }
}
