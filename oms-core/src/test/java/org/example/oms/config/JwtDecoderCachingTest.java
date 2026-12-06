package org.example.oms.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;

import org.example.oms.testsupport.TestJwtIssuer;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;

/**
 * SPEC-0097 AC-9 and AC-2: the production decoder fetches the issuer's keys once and keeps them, so
 * valid tokens keep working while the identity provider is down; issuer, audience, expiry and
 * signature are checked locally.
 */
class JwtDecoderCachingTest {

    @Test
    void cachedKeysServeTokensWhileTheIssuerIsDown() {
        TestJwtIssuer issuer = TestJwtIssuer.start();
        JwtDecoder decoder = SecurityConfig.jwtDecoder(TestJwtIssuer.ISSUER, issuer.jwkSetUri(), List.of(TestJwtIssuer.AUDIENCE));
        assertEquals(0, issuer.jwksRequests(), "keys are fetched lazily");

        for (int i = 0; i < 5; i++) {
            assertEquals("trader-1", decoder.decode(issuer.token("trader-" + 1)).getClaimAsString("preferred_username"));
        }
        assertEquals(1, issuer.jwksRequests(), "one fetch, not one per request");

        issuer.close();
        assertEquals("trader-2", decoder.decode(issuer.token("trader-2")).getClaimAsString("preferred_username"));
        assertEquals(1, issuer.jwksRequests());
    }

    @Test
    void issuerAudienceExpiryAndSignatureAreChecked() {
        try (TestJwtIssuer issuer = TestJwtIssuer.start()) {
            JwtDecoder decoder = SecurityConfig.jwtDecoder(TestJwtIssuer.ISSUER, issuer.jwkSetUri(), List.of(TestJwtIssuer.AUDIENCE));
            for (String bad : List.of(issuer.expired("u"), issuer.wrongIssuer("u"), issuer.wrongAudience("u"),
                    issuer.tampered("u"), "not-a-jwt")) {
                assertThrows(JwtException.class, () -> decoder.decode(bad));
            }
        }
    }

    @Test
    void keysThatCannotBeFetchedFailTheDecode() {
        TestJwtIssuer issuer = TestJwtIssuer.start();
        JwtDecoder decoder = SecurityConfig.jwtDecoder(TestJwtIssuer.ISSUER, issuer.jwkSetUri(), List.of(TestJwtIssuer.AUDIENCE));
        String token = issuer.token("u");
        issuer.close();
        assertThrows(JwtException.class, () -> decoder.decode(token));
    }
}
