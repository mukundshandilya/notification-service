package com.notification.security;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtDecoders;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.web.SecurityFilterChain;

@Configuration
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class SecurityConfiguration {

    @Bean
    JwtDecoder jwtDecoder(
            @Value("${notification.security.jwt.issuer-uri:}") String issuerUri,
            @Value("${notification.security.jwt.jwk-set-uri:}") String jwkSetUri) {
        if (issuerUri != null && !issuerUri.isBlank()) {
            return JwtDecoders.fromIssuerLocation(issuerUri);
        }
        if (jwkSetUri != null && !jwkSetUri.isBlank()) {
            NimbusJwtDecoder decoder = NimbusJwtDecoder.withJwkSetUri(jwkSetUri).build();
            decoder.setJwtValidator(JwtValidators.createDefault());
            return decoder;
        }
        return token -> {
            throw new JwtException("JWT issuer or JWK Set URI is not configured");
        };
    }

    @Bean
    SecurityFilterChain securityFilterChain(
            HttpSecurity http,
            JwtDecoder jwtDecoder,
            SecurityProblemWriter problemWriter,
            @Value("${notification.security.enabled:true}") boolean securityEnabled) throws Exception {
        http.csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(session ->
                        session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .exceptionHandling(exceptions -> exceptions
                        .authenticationEntryPoint((request, response, exception) ->
                                problemWriter.write(request, response,
                                        org.springframework.http.HttpStatus.UNAUTHORIZED,
                                        "UNAUTHENTICATED",
                                        "Authentication required",
                                        "A valid bearer token is required."))
                        .accessDeniedHandler((request, response, exception) ->
                                problemWriter.write(request, response,
                                        org.springframework.http.HttpStatus.FORBIDDEN,
                                        "FORBIDDEN",
                                        "Access denied",
                                        "The authenticated identity is not authorized for this resource.")))
                .authorizeHttpRequests(authorize -> {
                    // Keep authentication and endpoint scopes enforced whenever security is enabled.
                    if (securityEnabled) {
                        authorize.requestMatchers(HttpMethod.POST, "/notifications")
                                .hasAuthority("SCOPE_notifications.write");
                        authorize.requestMatchers(HttpMethod.GET, "/notifications/**")
                                .hasAuthority("SCOPE_notifications.read");
                        authorize.anyRequest().denyAll();
                    } else {
                        authorize.anyRequest().permitAll();
                    }
                });

        if (securityEnabled) {
            http.oauth2ResourceServer(oauth2 ->
                    oauth2.jwt(jwt -> jwt.decoder(jwtDecoder)));
        }
        return http.build();
    }
}
