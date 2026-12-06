package org.example.oms.config;

import java.net.MalformedURLException;
import java.net.URI;
import java.util.Arrays;
import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.ObjectPostProcessor;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AuthenticationEntryPointFailureHandler;

import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.jwk.source.JWKSourceBuilder;
import com.nimbusds.jose.proc.SecurityContext;
import com.nimbusds.jose.util.DefaultResourceRetriever;

/**
 * oms-core as an OAuth2 resource server (SPEC-0097), the same for the command instance and the
 * {@code query}-profile query service.
 *
 * <ul>
 *   <li>{@code /api/**} (command, query, admin views, metamodel) and anything unlisted needs a valid
 *       JWT bearer token: signature from the issuer's JWKS, {@code iss}, {@code aud} and expiry.
 *   <li>Actuator, the OpenAPI document and Swagger UI stay open (restricting actuator is SPEC-0098).
 *   <li>Without a valid token the answer is 401 with {@code WWW-Authenticate: Bearer} and an RFC 7807
 *       problem ({@link ProblemAuthenticationEntryPoint}); nothing reaches a controller.
 *   <li>Any authenticated caller may do anything: authorization is SPEC-0098.
 * </ul>
 */
@Configuration
@EnableWebSecurity
public class SecurityConfig {

    /** Paths that need no token. */
    static final String[] OPEN_PATHS = {
        "/actuator/**", "/v3/api-docs", "/v3/api-docs/**", "/v3/api-docs.yaml", "/swagger-ui/**", "/swagger-ui.html", "/", "/error"
    };

    /** Signing keys are fetched again at most this often, however many unknown key ids arrive. */
    static final long JWKS_MIN_REFETCH_INTERVAL_MS = 30_000;

    @Bean
    SecurityFilterChain apiSecurity(HttpSecurity http, JwtDecoder jwtDecoder, OmsJwtAuthenticationConverter converter,
            ProblemAuthenticationEntryPoint entryPoint) throws Exception {
        // The JWKS cannot be fetched → AuthenticationServiceException. By default the bearer filter
        // rethrows it (a 500); here it is a 401 like any other refused token (AC-9).
        AuthenticationEntryPointFailureHandler failureHandler = new AuthenticationEntryPointFailureHandler(entryPoint);
        failureHandler.setRethrowAuthenticationServiceException(false);
        http.csrf(csrf -> csrf.disable())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                // The MVC CORS mapping of WebConfig: a browser preflight passes without a token.
                .cors(Customizer.withDefaults())
                .authorizeHttpRequests(requests -> requests
                        .requestMatchers(OPEN_PATHS).permitAll()
                        .requestMatchers("/api/**").authenticated()
                        .anyRequest().authenticated())
                .exceptionHandling(exceptions -> exceptions.authenticationEntryPoint(entryPoint))
                .oauth2ResourceServer(resourceServer -> resourceServer
                        .authenticationEntryPoint(entryPoint)
                        .jwt(jwt -> jwt.decoder(jwtDecoder).jwtAuthenticationConverter(converter))
                        .withObjectPostProcessor(new ObjectPostProcessor<BearerTokenAuthenticationFilter>() {
                            @Override
                            public <O extends BearerTokenAuthenticationFilter> O postProcess(O filter) {
                                filter.setAuthenticationFailureHandler(failureHandler);
                                return filter;
                            }
                        }));
        return http.build();
    }

    @Bean
    JwtDecoder jwtDecoder(
            @Value("${spring.security.oauth2.resourceserver.jwt.issuer-uri}") String issuerUri,
            @Value("${spring.security.oauth2.resourceserver.jwt.jwk-set-uri}") String jwkSetUri,
            @Value("${spring.security.oauth2.resourceserver.jwt.audiences}") String audiences) {
        return jwtDecoder(issuerUri, jwkSetUri, Arrays.stream(audiences.split(",")).map(String::trim)
                .filter(audience -> !audience.isEmpty()).toList());
    }

    /**
     * Validates tokens locally against the issuer's signing keys. The keys are fetched lazily, once,
     * and kept without expiry: there is no call to the identity provider per request, and tokens
     * signed by a cached key keep working while it is down. A token naming an unknown key id makes
     * it fetch again (key rotation), at most once per {@link #JWKS_MIN_REFETCH_INTERVAL_MS}.
     */
    static JwtDecoder jwtDecoder(String issuerUri, String jwkSetUri, List<String> audiences) {
        JWKSource<SecurityContext> keys;
        try {
            keys = JWKSourceBuilder.<SecurityContext>create(URI.create(jwkSetUri).toURL(),
                            new DefaultResourceRetriever(2_000, 5_000, 1_000_000))
                    .cacheForever()
                    .rateLimited(JWKS_MIN_REFETCH_INTERVAL_MS)
                    .build();
        } catch (MalformedURLException | IllegalArgumentException e) {
            throw new IllegalStateException("Invalid JWKS URI " + jwkSetUri, e);
        }
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withJwkSource(keys).build();
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                JwtValidators.createDefaultWithIssuer(issuerUri),
                new JwtClaimValidator<List<String>>("aud",
                        aud -> aud != null && aud.stream().anyMatch(audiences::contains))));
        return decoder;
    }
}
