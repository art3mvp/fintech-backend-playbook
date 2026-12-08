package com.acme.invest.order.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.actuate.autoconfigure.security.servlet.EndpointRequest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import java.time.Duration;
import java.util.List;

/**
 * Spring Security 6 style: component-based SecurityFilterChain beans + lambda DSL
 * (WebSecurityConfigurerAdapter is gone). Two chains, evaluated in @Order; the first whose
 * securityMatcher matches the request wins, the others are not consulted.
 *
 * JWT resource server: the bearer token is validated locally (signature via the issuer's JWKS,
 * exp/nbf, iss, and aud from spring.security.oauth2.resourceserver.jwt.audiences). No call to the
 * auth server per request. Scopes in the "scope"/"scp" claim become SCOPE_xxx authorities.
 *
 * NOTE Boot 4: EndpointRequest moved packages with the modularisation; check the migration guide.
 */
@Configuration(proxyBeanMethods = false)
@EnableMethodSecurity   // enables @PreAuthorize/@PostAuthorize (prePostEnabled defaults to true)
public class SecurityConfig {

    @Bean
    @Order(1)
    SecurityFilterChain actuatorChain(HttpSecurity http) throws Exception {
        http.securityMatcher(EndpointRequest.toAnyEndpoint())
                .authorizeHttpRequests(auth -> auth
                        // probes + scraping; the management port is not exposed outside the cluster
                        .requestMatchers(EndpointRequest.to("health", "info", "prometheus")).permitAll()
                        .anyRequest().hasAuthority("SCOPE_ops:admin"))
                .oauth2ResourceServer(oauth -> oauth.jwt(Customizer.withDefaults()))
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .csrf(AbstractHttpConfigurer::disable);
        return http.build();
    }

    @Bean
    @Order(2)
    SecurityFilterChain apiChain(HttpSecurity http) throws Exception {
        http
                .cors(Customizer.withDefaults())                 // uses the CorsConfigurationSource bean below
                // CSRF protects cookie-authenticated browsers. A stateless API authenticated by a bearer
                // token in the Authorization header is not exposed to CSRF, so it is safe to disable here.
                // If you ever put the token in a cookie (BFF pattern), turn CSRF back on.
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/error").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/v1/orders/**").hasAuthority("SCOPE_orders:read")
                        .requestMatchers(HttpMethod.POST, "/api/v1/orders").hasAuthority("SCOPE_orders:write")
                        .requestMatchers(HttpMethod.DELETE, "/api/v1/orders/*").hasAuthority("SCOPE_orders:write")
                        .anyRequest().denyAll())                 // deny by default: new endpoints must be opened explicitly
                .oauth2ResourceServer(oauth -> oauth.jwt(Customizer.withDefaults()));
        // URL rules = coarse "can call this endpoint". Ownership ("is this MY account?") needs the
        // request data, so it lives in method security: @PreAuthorize + AccountAccess.
        return http.build();
    }

    @Bean
    CorsConfigurationSource corsConfigurationSource(
            @Value("${acme.cors.allowed-origins:}") List<String> allowedOrigins) {
        var cors = new CorsConfiguration();
        cors.setAllowedOrigins(allowedOrigins);                 // explicit list, never "*" with credentials
        cors.setAllowedMethods(List.of("GET", "POST", "DELETE"));
        cors.setAllowedHeaders(List.of("Authorization", "Content-Type", "Idempotency-Key"));
        cors.setExposedHeaders(List.of("Location", "Retry-After"));
        cors.setMaxAge(Duration.ofHours(1));                    // cache preflight responses
        var source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/api/**", cors);
        return source;
    }
}
