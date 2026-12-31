package org.omslab.streaming.security;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.rsocket.EnableRSocketSecurity;
import org.springframework.security.config.annotation.rsocket.RSocketSecurity;
import org.springframework.security.config.annotation.web.reactive.EnableWebFluxSecurity;
import org.springframework.security.config.web.server.ServerHttpSecurity;
import org.springframework.security.rsocket.core.PayloadSocketAcceptorInterceptor;
import org.springframework.security.web.server.SecurityWebFilterChain;

/**
 * Who may subscribe to the streams (SPEC-0105).
 *
 * <ul>
 *   <li><b>RSocket</b> (port 7000): {@code orders.stream} and {@code executions.stream} need a valid
 *       bearer token in the request's {@code message/x.rsocket.authentication.v0} metadata, validated
 *       like oms-core validates it (issuer, keys, audience, expiry). The token travels on each
 *       request, not only at setup, so every subscription presents a current token. A request
 *       without one, or with an invalid or expired one, ends with an error before the handler runs.
 *       Setup and the {@code health} route need none.
 *   <li><b>HTTP</b> (port 8092): unchanged by this ticket, everything open as before (actuator,
 *       metadata, the dev test endpoints). Adding Spring Security would otherwise lock it.
 * </ul>
 */
@Configuration
@EnableRSocketSecurity
@EnableWebFluxSecurity
public class RSocketSecurityConfig {

    @Bean
    PayloadSocketAcceptorInterceptor rsocketInterceptor(RSocketSecurity rsocket) {
        return rsocket
                .authorizePayload(authorize -> authorize
                        .setup().permitAll()
                        .route("health").permitAll()
                        .anyRequest().authenticated()
                        .anyExchange().permitAll())
                .jwt(Customizer.withDefaults())
                .build();
    }

    @Bean
    SecurityWebFilterChain httpUnchanged(ServerHttpSecurity http) {
        // No CSRF protection: every HTTP endpoint only reads, so there is nothing to forge
        // (SPEC-0195, HttpEndpointsReadOnlyTest). An endpoint that writes needs a login first.
        return http
                .csrf(ServerHttpSecurity.CsrfSpec::disable)
                .httpBasic(ServerHttpSecurity.HttpBasicSpec::disable)
                .formLogin(ServerHttpSecurity.FormLoginSpec::disable)
                .authorizeExchange(exchanges -> exchanges.anyExchange().permitAll())
                .build();
    }
}
