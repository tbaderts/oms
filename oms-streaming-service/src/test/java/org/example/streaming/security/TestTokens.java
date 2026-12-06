package org.example.streaming.security;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.security.oauth2.jwt.NimbusReactiveJwtDecoder;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;

import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import com.nimbusds.jose.proc.SecurityContext;

/**
 * A local stand-in for the identity provider in the streaming tests (SPEC-0105): mints tokens with
 * its own RSA key, and a decoder that accepts exactly those, with the issuer and audience checks the
 * service applies in a running stack. No Keycloak.
 */
public final class TestTokens {

    public static final String ISSUER = "https://test-issuer.oms";
    public static final String AUDIENCE = "oms-core";

    private static final RSAKey KEY = rsaKey();
    private static final RSAKey FOREIGN_KEY = rsaKey();

    private TestTokens() {}

    /** A decoder that trusts {@link #token} and validates expiry, issuer and audience. */
    public static ReactiveJwtDecoder decoder() {
        try {
            NimbusReactiveJwtDecoder decoder = NimbusReactiveJwtDecoder.withPublicKey(KEY.toRSAPublicKey()).build();
            decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                    JwtValidators.createDefaultWithIssuer(ISSUER),
                    new JwtClaimValidator<List<String>>("aud", aud -> aud != null && aud.contains(AUDIENCE))));
            return decoder;
        } catch (com.nimbusds.jose.JOSEException e) {
            throw new IllegalStateException(e);
        }
    }

    /** A valid token for this user entitled to these accounts; {@code null}: no {@code oms_accounts} claim. */
    public static String token(String user, List<String> accounts) {
        return sign(KEY, claims(user, accounts));
    }

    public static String expired(String user) {
        Map<String, Object> claims = claims(user, List.of("*"));
        claims.put("iat", Instant.now().minus(Duration.ofHours(2)));
        claims.put("exp", Instant.now().minus(Duration.ofHours(1)));
        return sign(KEY, claims);
    }

    /** Signed by a key the decoder does not trust. */
    public static String foreign(String user) {
        return sign(FOREIGN_KEY, claims(user, List.of("*")));
    }

    private static Map<String, Object> claims(String user, List<String> accounts) {
        Map<String, Object> claims = new LinkedHashMap<>();
        Instant now = Instant.now();
        claims.put("iss", ISSUER);
        claims.put("aud", List.of(AUDIENCE));
        claims.put("sub", user);
        claims.put("preferred_username", user);
        if (accounts != null) {
            claims.put("oms_accounts", accounts);
        }
        claims.put("iat", now);
        claims.put("exp", now.plus(Duration.ofMinutes(5)));
        return claims;
    }

    private static String sign(RSAKey with, Map<String, Object> claims) {
        NimbusJwtEncoder encoder = new NimbusJwtEncoder(new ImmutableJWKSet<SecurityContext>(new JWKSet(with)));
        JwtClaimsSet.Builder set = JwtClaimsSet.builder();
        claims.forEach(set::claim);
        JwsHeader header = JwsHeader.with(SignatureAlgorithm.RS256).keyId(with.getKeyID()).type("JWT").build();
        return encoder.encode(JwtEncoderParameters.from(header, set.build())).getTokenValue();
    }

    private static RSAKey rsaKey() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            KeyPair pair = generator.generateKeyPair();
            return new RSAKey.Builder((RSAPublicKey) pair.getPublic())
                    .privateKey((RSAPrivateKey) pair.getPrivate())
                    .keyID(UUID.randomUUID().toString())
                    .build();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
