package com.acme.invest.security;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimNames;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.web.SecurityFilterChain;

import java.util.Collection;

/**
 * order-service as an OAuth2 resource server. Customers authenticate at the identity provider (OIDC, with
 * MFA/SCA where required); the mobile/web app sends the access token as a Bearer token.
 *
 * Two layers of authorisation, both required:
 *  1. Coarse, here: is the token valid, for THIS API (audience), with the right scope for the operation?
 *  2. Fine, at the method: does accountId in the path belong to the caller? (@PreAuthorize + AccountAccessGuard)
 * Layer 1 alone is exactly how BOLA/IDOR happens: a valid token with orders:write for account A used on account B.
 */
@Configuration
@EnableMethodSecurity // enables @PreAuthorize / @PostAuthorize
public class SecurityConfig {

    @Bean
    SecurityFilterChain api(HttpSecurity http) throws Exception {
        http
            // Stateless bearer-token API: no cookies, no session, so CSRF protection does not apply.
            // If you ever authenticate with cookies (BFF pattern), CSRF protection must come back.
            .csrf(csrf -> csrf.disable())
            .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .authorizeHttpRequests(auth -> auth
                .requestMatchers("/actuator/health/**").permitAll()
                .requestMatchers(HttpMethod.POST, "/v1/accounts/*/orders").hasAuthority("SCOPE_orders:write")
                .requestMatchers(HttpMethod.DELETE, "/v1/accounts/*/orders/*").hasAuthority("SCOPE_orders:write")
                .requestMatchers(HttpMethod.GET, "/v1/accounts/*/orders/**").hasAuthority("SCOPE_orders:read")
                .anyRequest().denyAll()) // deny by default: a new endpoint is closed until someone opens it on purpose
            .oauth2ResourceServer(oauth2 -> oauth2.jwt(Customizer.withDefaults())); // default converter maps "scope" -> SCOPE_*
        return http.build();
    }

    /**
     * JWT validation is where most JWT bugs live. This decoder:
     *  - fetches keys from the IdP's JWKS endpoint (keys rotate; never hard-code a public key),
     *  - accepts ONLY RS256: no "alg":"none", no HS256-with-the-public-key confusion,
     *  - validates exp/nbf (with small clock skew), issuer, and audience.
     */
    @Bean
    JwtDecoder jwtDecoder(@Value("${acme.security.jwt.jwks-uri}") String jwksUri,
                          @Value("${acme.security.jwt.issuer}") String issuer,
                          @Value("${acme.security.jwt.audience}") String audience) {
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withJwkSetUri(jwksUri)
                .jwsAlgorithm(SignatureAlgorithm.RS256)
                .build();

        OAuth2TokenValidator<Jwt> audienceValidator = new JwtClaimValidator<Collection<String>>(
                JwtClaimNames.AUD, aud -> aud != null && aud.contains(audience)); // token minted for another API is rejected
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                JwtValidators.createDefaultWithIssuer(issuer), // timestamps + issuer
                audienceValidator));
        return decoder;
    }
}
