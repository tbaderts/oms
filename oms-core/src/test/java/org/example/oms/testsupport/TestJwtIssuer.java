package org.example.oms.testsupport;

import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import org.example.oms.security.OmsRole;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;

import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import com.nimbusds.jose.proc.SecurityContext;
import com.sun.net.httpserver.HttpServer;

/**
 * A local stand-in for the identity provider (SPEC-0097), modelled on {@code MockOtlpReceiver}: a JDK
 * {@link HttpServer} on a random port that serves its signing key at {@code /jwks} and counts those
 * requests, and mints tokens with that key. Tests need no Keycloak.
 */
public final class TestJwtIssuer implements AutoCloseable {

    public static final String ISSUER = "https://test-issuer.oms";
    public static final String AUDIENCE = "oms-core";

    private static TestJwtIssuer shared;

    private final HttpServer server;
    private final RSAKey key;
    private final RSAKey foreignKey;
    private final AtomicInteger jwksRequests = new AtomicInteger();

    private TestJwtIssuer() {
        this.key = rsaKey();
        this.foreignKey = new RSAKey.Builder(rsaKey()).keyID(key.getKeyID()).build();
        try {
            this.server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        String jwks = new JWKSet(key.toPublicJWK()).toString();
        server.createContext("/jwks", exchange -> {
            jwksRequests.incrementAndGet();
            byte[] body = jwks.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.start();
    }

    /** A new issuer of its own, started; close it when done. */
    public static TestJwtIssuer start() {
        return new TestJwtIssuer();
    }

    /** One issuer for every integration context of the JVM, started on first use and never stopped. */
    public static synchronized TestJwtIssuer shared() {
        if (shared == null) {
            shared = new TestJwtIssuer();
        }
        return shared;
    }

    public String jwkSetUri() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/jwks";
    }

    /** The oms-core settings that make an instance trust this issuer. */
    public Map<String, Object> properties() {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("spring.security.oauth2.resourceserver.jwt.issuer-uri", ISSUER);
        properties.put("spring.security.oauth2.resourceserver.jwt.jwk-set-uri", jwkSetUri());
        properties.put("spring.security.oauth2.resourceserver.jwt.audiences", AUDIENCE);
        return properties;
    }

    public int jwksRequests() {
        return jwksRequests.get();
    }

    /** Stops serving keys, as an identity provider that has gone down. */
    @Override
    public void close() {
        server.stop(0);
    }

    /** A valid token for this user ({@code preferred_username} and {@code sub}). */
    public String token(String user) {
        return token(claims(user));
    }

    /**
     * A valid token for this user holding these OMS roles in {@code realm_access.roles}, as the
     * development Keycloak issues them (SPEC-0098). No roles: a valid token without any OMS role.
     */
    public String token(String user, OmsRole... roles) {
        Map<String, Object> claims = claims(user);
        claims.put("realm_access", Map.of("roles", Arrays.stream(roles).map(OmsRole::roleName).toList()));
        return token(claims);
    }

    /** {@code Authorization} header value for a valid token of this user holding these OMS roles. */
    public String bearer(String user, OmsRole... roles) {
        return "Bearer " + token(user, roles);
    }

    /** A token with exactly these claims, signed with the served key. */
    public String token(Map<String, Object> claims) {
        return sign(key, claims);
    }

    /** {@code Authorization} header value for a valid token of this user. */
    public String bearer(String user) {
        return "Bearer " + token(user);
    }

    public String expired(String user) {
        Map<String, Object> claims = claims(user);
        claims.put("iat", Instant.now().minus(Duration.ofHours(2)));
        claims.put("exp", Instant.now().minus(Duration.ofHours(1)));
        return token(claims);
    }

    public String wrongIssuer(String user) {
        Map<String, Object> claims = claims(user);
        claims.put("iss", "https://someone-else.example");
        return token(claims);
    }

    public String wrongAudience(String user) {
        Map<String, Object> claims = claims(user);
        claims.put("aud", List.of("another-api"));
        return token(claims);
    }

    /** A token whose signature does not verify: same key id, signed with a different key. */
    public String tampered(String user) {
        return sign(foreignKey, claims(user));
    }

    /**
     * A valid token for this user holding these OMS roles and entitled to exactly these accounts
     * (SPEC-0105): {@code null} leaves the {@code oms_accounts} claim out (a reader entitled to
     * nothing), an empty list is an empty claim, {@code List.of("*")} is every account.
     */
    public String tokenForAccounts(String user, List<String> accounts, OmsRole... roles) {
        Map<String, Object> claims = claims(user);
        claims.put("realm_access", Map.of("roles", Arrays.stream(roles).map(OmsRole::roleName).toList()));
        if (accounts == null) {
            claims.remove(ACCOUNTS_CLAIM);
        } else {
            claims.put(ACCOUNTS_CLAIM, List.copyOf(accounts));
        }
        return token(claims);
    }

    /** {@code Authorization} header value for {@link #tokenForAccounts(String, List, OmsRole...)}. */
    public String bearerForAccounts(String user, List<String> accounts, OmsRole... roles) {
        return "Bearer " + tokenForAccounts(user, accounts, roles);
    }

    /** The entitlement claim (SPEC-0105). */
    public static final String ACCOUNTS_CLAIM = "oms_accounts";

    /**
     * The claims of a valid token for this user, to be changed by the caller. Entitled to every
     * account ({@code oms_accounts: ["*"]}, SPEC-0105), so tests that are not about entitlements see
     * every order; entitlement tests use {@link #tokenForAccounts(String, List, OmsRole...)}.
     */
    public Map<String, Object> claims(String user) {
        Map<String, Object> claims = new LinkedHashMap<>();
        Instant now = Instant.now();
        claims.put("iss", ISSUER);
        claims.put("aud", List.of(AUDIENCE));
        claims.put("sub", UUID.nameUUIDFromBytes(user.getBytes(StandardCharsets.UTF_8)).toString());
        claims.put("preferred_username", user);
        claims.put(ACCOUNTS_CLAIM, List.of("*"));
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
