package com.grandvista.bookingservice.config;

import com.grandvista.bookingservice.security.SecurityErrorWriter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import com.grandvista.bookingservice.security.AccountStatusFilter;
import com.grandvista.bookingservice.security.AuthStatusClient;
import com.grandvista.bookingservice.security.InternalApiKeyFilter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpMethod;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import java.time.Clock;
import java.time.Duration;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.web.SecurityFilterChain;

@Configuration
@EnableMethodSecurity
public class SecurityConfig {

    /**
     * Zero on purpose and not configurable: every authenticated request asks the Auth Service, because a password
     * change must sign old tokens out on the very next request. A cached answer would bring back a window in which
     * an old token still works.
     */
    private static final Duration NO_ACCOUNT_CACHE = Duration.ZERO;

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http, SecurityErrorWriter errorWriter,
                                            @Value("${grandvista.internal.api-key}") String internalApiKey,
                                            AuthStatusClient authStatusClient,
                                            Clock clock)
            throws Exception {
        http
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .httpBasic(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/actuator/health", "/actuator/info", "/error").permitAll()
                        .requestMatchers("/v3/api-docs/**", "/swagger-ui/**", "/swagger-ui.html").permitAll()
                        // service-to-service (internal API key)
                        .requestMatchers("/internal/**").access(InternalApiKeyFilter.requireVerifiedKey())
                        // Guests create, pay and list their own bookings
                        .requestMatchers(HttpMethod.POST, "/bookings", "/bookings/*/pay").hasRole("USER")
                        .requestMatchers(HttpMethod.GET, "/bookings/my").hasRole("USER")
                        // Administrative overview
                        .requestMatchers(HttpMethod.GET, "/bookings").hasRole("ADMIN")
                        // Details / cancel: owner or admin (ownership is checked in the service layer)
                        .requestMatchers("/bookings/**").hasAnyRole("USER", "ADMIN")
                        .anyRequest().authenticated())
                .addFilterBefore(new InternalApiKeyFilter(internalApiKey, errorWriter),
                        BearerTokenAuthenticationFilter.class)
                // Creating a booking is the one call that must never rely on a cached account answer.
                .addFilterAfter(new AccountStatusFilter(authStatusClient, errorWriter, NO_ACCOUNT_CACHE,
                        request -> "POST".equals(request.getMethod())
                                && "/bookings".equals(request.getRequestURI()), clock),
                        BearerTokenAuthenticationFilter.class)
                .oauth2ResourceServer(oauth2 -> oauth2
                        .jwt(jwt -> jwt.jwtAuthenticationConverter(jwtAuthenticationConverter()))
                        .authenticationEntryPoint(errorWriter)
                        .accessDeniedHandler(errorWriter))
                .exceptionHandling(ex -> ex
                        .authenticationEntryPoint(errorWriter)
                        .accessDeniedHandler(errorWriter));
        return http.build();
    }

    @Bean
    JwtDecoder jwtDecoder(JwtProperties properties) {
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withSecretKey(properties.verificationKey())
                .macAlgorithm(MacAlgorithm.HS256)
                .build();
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                JwtValidators.createDefaultWithIssuer(properties.issuer())));
        return decoder;
    }

    private JwtAuthenticationConverter jwtAuthenticationConverter() {
        JwtGrantedAuthoritiesConverter authorities = new JwtGrantedAuthoritiesConverter();
        authorities.setAuthoritiesClaimName("roles");
        authorities.setAuthorityPrefix("");
        JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(authorities);
        return converter;
    }
}
