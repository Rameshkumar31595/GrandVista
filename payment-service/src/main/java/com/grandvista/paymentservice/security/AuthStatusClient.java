package com.grandvista.paymentservice.security;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.client.loadbalancer.DeferringLoadBalancerInterceptor;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.net.http.HttpClient;
import java.time.Duration;

/**
 * Asks the Auth Service (by its Eureka name, with the internal API key) whether a user still exists and which
 * role the account has now. A JWT alone cannot say that: it stays cryptographically valid until it expires.
 */
@Component
public class AuthStatusClient {

    static final String KEY_HEADER = "X-Internal-Api-Key";

    private final RestClient restClient;
    private final String internalApiKey;

    public AuthStatusClient(DeferringLoadBalancerInterceptor loadBalancerInterceptor,
                            @Value("${grandvista.clients.auth-service-url:http://AUTH-SERVICE}") String authServiceUrl,
                            @Value("${grandvista.internal.api-key}") String internalApiKey,
                            @Value("${grandvista.clients.account-check-connect-timeout:3s}") Duration connectTimeout,
                            @Value("${grandvista.clients.account-check-read-timeout:8s}") Duration readTimeout) {
        HttpClient httpClient = HttpClient.newBuilder().connectTimeout(connectTimeout).build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(readTimeout);
        this.restClient = RestClient.builder()
                .baseUrl(authServiceUrl)
                .requestFactory(requestFactory)
                .requestInterceptor(loadBalancerInterceptor)
                .build();
        this.internalApiKey = internalApiKey;
    }

    public AccountStatus fetch(long userId) {
        try {
            AccountStatus status = restClient.get()
                    .uri("/internal/users/{id}/status", userId)
                    .header(KEY_HEADER, internalApiKey)
                    .retrieve()
                    .body(AccountStatus.class);
            if (status == null) {
                throw new AccountCheckUnavailableException("Empty account check answer", null);
            }
            return status;
        } catch (AccountCheckUnavailableException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            throw new AccountCheckUnavailableException("Account check failed", ex);
        }
    }
}
