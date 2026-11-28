package com.grandvista.authservice.config;

import com.grandvista.authservice.repository.UserRepository;
import com.grandvista.authservice.security.InternalApiKeyFilter;
import com.grandvista.authservice.security.JwtTokenProvider;
import com.grandvista.authservice.security.SecurityErrorWriter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.ProviderManager;
import org.springframework.security.authentication.dao.DaoAuthenticationProvider;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.web.SecurityFilterChain;

@Configuration
@EnableMethodSecurity
public class SecurityConfig {

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http, SecurityErrorWriter errorWriter,
                                            JwtAuthenticationConverter jwtAuthenticationConverter,
                                            com.grandvista.authservice.repository.UserRepository userRepository,
                                            @org.springframework.beans.factory.annotation.Value("${grandvista.internal.api-key:}") String internalApiKey)
            throws Exception {
        http
                // Stateless REST API authenticated by bearer tokens: no session, no cookies, so CSRF does not apply.
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .httpBasic(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .authorizeHttpRequests(auth -> auth
                        // ---- public ----
                        .requestMatchers(HttpMethod.POST, "/auth/register", "/auth/login",
                                "/auth/register/send-code", "/auth/register/verify-code",
                                "/auth/password/forgot", "/auth/password/reset").permitAll()
                        .requestMatchers(HttpMethod.GET, "/auth/register/config").permitAll()
                        // review demo login: the service itself answers 403 unless DEMO_MODE_ENABLED=true
                        .requestMatchers(HttpMethod.GET, "/auth/demo/accounts").permitAll()
                        .requestMatchers(HttpMethod.POST, "/auth/demo/login").permitAll()
                        .requestMatchers("/actuator/health", "/actuator/info").permitAll()
                        .requestMatchers("/v3/api-docs/**", "/swagger-ui/**", "/swagger-ui.html").permitAll()
                        .requestMatchers("/error").permitAll()
                        // ---- service-to-service (internal API key) ----
                        .requestMatchers("/internal/**").access(InternalApiKeyFilter.requireVerifiedKey())
                        // ---- admin ----
                        .requestMatchers("/auth/users/**").hasRole("ADMIN")
                        // ---- everything else needs a valid JWT ----
                        .anyRequest().authenticated())
                .addFilterBefore(new InternalApiKeyFilter(internalApiKey, errorWriter),
                        org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter.class)
                .addFilterAfter(new com.grandvista.authservice.security.PasswordChangedFilter(userRepository, errorWriter),
                        org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter.class)
                .oauth2ResourceServer(oauth2 -> oauth2
                        .jwt(jwt -> jwt.jwtAuthenticationConverter(jwtAuthenticationConverter))
                        .authenticationEntryPoint(errorWriter)
                        .accessDeniedHandler(errorWriter))
                .exceptionHandling(ex -> ex
                        .authenticationEntryPoint(errorWriter)
                        .accessDeniedHandler(errorWriter));
        // CORS is intentionally NOT configured here: browsers reach this service only through
        // the API Gateway, which owns the single, centralized CORS policy.
        return http.build();
    }

    /** Maps the "roles" claim (e.g. ["ROLE_ADMIN"]) directly to Spring Security authorities. */
    @Bean
    JwtAuthenticationConverter jwtAuthenticationConverter() {
        JwtGrantedAuthoritiesConverter authorities = new JwtGrantedAuthoritiesConverter();
        authorities.setAuthoritiesClaimName(JwtTokenProvider.ROLES_CLAIM);
        authorities.setAuthorityPrefix("");
        JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(authorities);
        return converter;
    }

    @Bean
    PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    UserDetailsService userDetailsService(UserRepository userRepository) {
        return email -> userRepository.findByEmail(email.trim().toLowerCase())
                .map(user -> org.springframework.security.core.userdetails.User
                        .withUsername(user.getEmail())
                        .password(user.getPassword())
                        .authorities(user.getRole().name())
                        .build())
                .orElseThrow(() -> new UsernameNotFoundException("User not found"));
    }

    /** Used only by the login endpoint to verify email + BCrypt password. */
    @Bean
    AuthenticationManager authenticationManager(UserDetailsService userDetailsService, PasswordEncoder passwordEncoder) {
        DaoAuthenticationProvider provider = new DaoAuthenticationProvider(userDetailsService);
        provider.setPasswordEncoder(passwordEncoder);
        return new ProviderManager(provider);
    }
}
