package com.acme.invest.order.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;

/**
 * Resource-server setup: every request needs a valid JWT (signature, issuer, expiry and audience checked by
 * Spring Security from spring.security.oauth2.resourceserver.jwt.* properties).
 * Scopes gate the API coarsely ("may this client place orders at all"); AccountAccessPolicy gates objects.
 */
@Configuration(proxyBeanMethods = false)
public class SecurityConfig {

    @Bean
    SecurityFilterChain api(HttpSecurity http) throws Exception {
        http
                // Stateless bearer-token API: no session, no cookies, so CSRF protection is not needed.
                // (If a browser ever authenticates with cookies, CSRF must come back on.)
                .csrf(csrf -> csrf.disable())
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .cors(Customizer.withDefaults())   // uses a CorsConfigurationSource bean if present; none = no CORS
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/actuator/health/**").permitAll()
                        .requestMatchers(HttpMethod.GET, "/v1/**").hasAuthority("SCOPE_orders:read")
                        .requestMatchers(HttpMethod.POST, "/v1/**").hasAuthority("SCOPE_orders:write")
                        .requestMatchers(HttpMethod.PATCH, "/v1/**").hasAuthority("SCOPE_orders:write")
                        .anyRequest().denyAll())   // deny by default: a new endpoint must be consciously opened
                .oauth2ResourceServer(rs -> rs.jwt(Customizer.withDefaults()));
        return http.build();
    }
}
