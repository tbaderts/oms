package org.example.oms.config;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.env.MockEnvironment;

/** SPEC-0097: an instance without issuer, JWKS URI or audience refuses to start, naming the setting. */
class SecurityPropertiesGuardTest {

    private static MockEnvironment configured() {
        return new MockEnvironment()
                .withProperty(SecurityPropertiesGuard.ISSUER_URI, "http://localhost:8180/realms/oms")
                .withProperty(SecurityPropertiesGuard.JWK_SET_URI, "http://keycloak:8180/realms/oms/protocol/openid-connect/certs")
                .withProperty(SecurityPropertiesGuard.AUDIENCES, "oms-core");
    }

    @Test
    void startsWhenAllAreSet() {
        assertDoesNotThrow(() -> new SecurityPropertiesGuard(configured()).afterPropertiesSet());
    }

    @ParameterizedTest
    @ValueSource(strings = {
        SecurityPropertiesGuard.ISSUER_URI, SecurityPropertiesGuard.JWK_SET_URI, SecurityPropertiesGuard.AUDIENCES
    })
    void aBlankSettingRefusesStartUpAndNamesIt(String property) {
        MockEnvironment environment = configured().withProperty(property, " ");
        IllegalStateException refused = assertThrows(IllegalStateException.class,
                () -> new SecurityPropertiesGuard(environment).afterPropertiesSet());
        assertTrue(refused.getMessage().contains(property), refused.getMessage());
    }

    @Test
    void anUnsetSettingRefusesStartUp() {
        MockEnvironment environment = new MockEnvironment()
                .withProperty(SecurityPropertiesGuard.ISSUER_URI, "http://issuer")
                .withProperty(SecurityPropertiesGuard.AUDIENCES, "oms-core");
        IllegalStateException refused = assertThrows(IllegalStateException.class,
                () -> new SecurityPropertiesGuard(environment).afterPropertiesSet());
        assertTrue(refused.getMessage().contains(SecurityPropertiesGuard.JWK_SET_URI), refused.getMessage());
    }
}
