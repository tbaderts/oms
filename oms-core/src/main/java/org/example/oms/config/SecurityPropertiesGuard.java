package org.example.oms.config;

import java.util.ArrayList;
import java.util.List;

import org.springframework.beans.factory.InitializingBean;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * Refuses to start an instance whose token validation is not configured (SPEC-0097). There is no
 * switch that turns authentication off; a blank issuer, JWKS URI or audience would only produce an
 * instance that refuses every API call, so it fails at start-up instead, naming the property.
 */
@Component
public class SecurityPropertiesGuard implements InitializingBean {

    static final String ISSUER_URI = "spring.security.oauth2.resourceserver.jwt.issuer-uri";
    static final String JWK_SET_URI = "spring.security.oauth2.resourceserver.jwt.jwk-set-uri";
    static final String AUDIENCES = "spring.security.oauth2.resourceserver.jwt.audiences";

    private static final List<String> REQUIRED = List.of(ISSUER_URI, JWK_SET_URI, AUDIENCES);

    private final Environment environment;

    public SecurityPropertiesGuard(Environment environment) {
        this.environment = environment;
    }

    @Override
    public void afterPropertiesSet() {
        List<String> missing = missing(environment);
        if (!missing.isEmpty()) {
            throw new IllegalStateException("oms-core validates bearer tokens (SPEC-0097), but these settings are blank: "
                    + missing + ". Set them (OMS_AUTH_ISSUER_URI, OMS_AUTH_JWK_SET_URI, OMS_AUTH_AUDIENCE).");
        }
    }

    /** The required properties that are unset or blank; empty when all are set. */
    static List<String> missing(Environment environment) {
        List<String> missing = new ArrayList<>();
        for (String name : REQUIRED) {
            String value = environment.getProperty(name);
            if (value == null || value.isBlank()) {
                missing.add(name);
            }
        }
        return missing;
    }
}
