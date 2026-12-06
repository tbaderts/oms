package org.example.oms.config;

import java.util.List;

import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import io.swagger.v3.oas.annotations.enums.SecuritySchemeType;
import io.swagger.v3.oas.annotations.security.SecurityScheme;
import io.swagger.v3.oas.models.security.SecurityRequirement;

/**
 * Declares the bearer authentication of SPEC-0097 in the OpenAPI document springdoc builds from the
 * controllers, as the contracts in oms-contracts declare it, so Swagger UI shows "Authorize" and
 * sends the token.
 */
@Configuration
@SecurityScheme(name = OpenApiSecurityConfig.BEARER_AUTH, type = SecuritySchemeType.HTTP, scheme = "bearer",
        bearerFormat = "JWT", description = "An OAuth2 access token (JWT) from the configured issuer, audience oms-core")
public class OpenApiSecurityConfig {

    static final String BEARER_AUTH = "bearerAuth";

    @Bean
    OpenApiCustomizer bearerAuthEverywhere() {
        return openApi -> openApi.setSecurity(List.of(new SecurityRequirement().addList(BEARER_AUTH)));
    }
}
