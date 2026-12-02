package com.sadafm.userservice.support;

import com.auth0.jwt.JWT;
import com.auth0.jwt.JWTCreator;
import com.auth0.jwt.algorithms.Algorithm;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.JWSObject;
import com.nimbusds.jose.Payload;
import com.nimbusds.jose.crypto.ECDSASigner;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import com.nimbusds.jose.util.Base64URL;
import com.nimbusds.jose.util.JSONObjectUtils;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigInteger;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * A stand-in for the Auth0 tenant: an RSA key pair, a JWKS endpoint that publishes its public half, and access tokens shaped like Auth0's
 * (RS256, {@code kid}, issuer, audience, an {@code auth0|...} subject that is not a UUID, and the custom user-id claim an Auth0 Action adds).
 * The service validates them through its real configuration, so the tests exercise the same path as production, signature check included.
 */
public final class FakeAuth0 {

    public static final String ISSUER = "https://SadaFM-test.eu.auth0.com/";
    public static final String AUDIENCE = "https://api.SadaFM.test";
    public static final String USER_ID_CLAIM = "https://sadafm.app/user_id";
    private static final String KEY_ID = "test-key";

    private static final KeyPair KEYS = newKeyPair();
    private static final String JWKS_URL = startJwksServer();

    private FakeAuth0() {
    }

    /**
     * The properties that point the service at this fake tenant instead of the real one. The user-id claim name is deliberately not among
     * them: the service must read it from its own application.yml, as in production (an override here once hid a placeholder that resolved
     * to {@code //SadaFM.app/user_id}, so every real token was rejected).
     */
    public static Map<String, String> properties() {
        return Map.of(
                "micronaut.security.token.jwt.signatures.jwks.auth0.url", JWKS_URL,
                "micronaut.security.token.jwt.claims-validators.issuer", ISSUER,
                "micronaut.security.token.jwt.claims-validators.audience", AUDIENCE);
    }

    /** A valid access token for this user. */
    public static String tokenFor(UUID userId) {
        return sign(baseToken("auth0|" + userId).withClaim(USER_ID_CLAIM, userId.toString()), KEYS);
    }

    // ---- DPoP (RFC 9449) -------------------------------------------------------------------------------------
    // Nimbus is used for the proofs because it is the same library the service verifies them with; the Auth0 SDK's proofs are
    // ES256 over a P-256 key, so the helpers below mint exactly that shape.

    /** A fresh P-256 key pair for DPoP proofs, as the Auth0 SPA SDK generates per browser session. */
    public static ECKey newDpopKey() {
        try {
            return new ECKeyGenerator(Curve.P_256).generate();
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The RFC 7638 thumbprint of the key's public half: the value an access token carries in {@code cnf.jkt}. */
    public static String dpopKeyThumbprint(ECKey key) {
        try {
            return key.toPublicJWK().computeThumbprint().toString();
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
    }

    /** A valid access token for this user, bound to a DPoP key via the {@code cnf.jkt} claim. */
    public static String tokenFor(UUID userId, ECKey dpopKey) {
        return sign(baseToken("auth0|" + userId)
                .withClaim(USER_ID_CLAIM, userId.toString())
                .withClaim("cnf", Map.of("jkt", dpopKeyThumbprint(dpopKey))), KEYS);
    }

    /** The standard DPoP proof claims for this request, minted now. */
    public static Map<String, Object> dpopProofClaims(String method, String url, String accessToken) {
        return dpopProofClaims(method, url, accessToken, Instant.now().getEpochSecond());
    }

    /** The standard DPoP proof claims for this request, with an explicit {@code iat} (for stale or future proofs). */
    public static Map<String, Object> dpopProofClaims(String method, String url, String accessToken, long iatEpochSeconds) {
        return Map.of(
                "jti", UUID.randomUUID().toString(),
                "htm", method,
                "htu", url,
                "iat", iatEpochSeconds,
                "ath", athFor(accessToken));
    }

    /** The standard DPoP proof header: ES256, {@code typ: dpop+jwt}, the key's public half. */
    public static JWSHeader dpopProofHeader(ECKey key) {
        return new JWSHeader.Builder(JWSAlgorithm.ES256)
                .type(new JOSEObjectType("dpop+jwt"))
                .jwk(key.toPublicJWK())
                .build();
    }

    /**
     * Serializes these proof claims under this header, signed with this key.
     */
    public static String signProof(JWSHeader header, Map<String, Object> claims, ECKey signingKey) {
        try {
            JWSObject proof = new JWSObject(header, new Payload(claims));
            proof.sign(new ECDSASigner(signingKey));
            return proof.serialize();
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * An unsigned proof ({@code alg: none}) for these claims, built by hand: Nimbus's JWS header builder refuses {@code alg: none},
     * so the compact serialization is assembled from the header and payload JSON directly.
     */
    public static String unsignedProof(ECKey key, Map<String, Object> claims) {
        try {
            Map<String, Object> header = new LinkedHashMap<>();
            header.put("alg", "none");
            header.put("typ", "dpop+jwt");
            header.put("jwk", JSONObjectUtils.parse(key.toPublicJWK().toJSONString()));
            return Base64URL.encode(JSONObjectUtils.toJSONString(header)).toString()
                    + "." + Base64URL.encode(JSONObjectUtils.toJSONString(claims)).toString() + ".";
        } catch (java.text.ParseException e) {
            throw new IllegalStateException(e);
        }
    }

    /** A valid DPoP proof for this request, signed with this key. */
    public static String dpopProofFor(String method, String url, String accessToken, ECKey key) {
        return signProof(dpopProofHeader(key), dpopProofClaims(method, url, accessToken), key);
    }

    /** A DPoP proof for this request with an explicit {@code iat}, for stale or future proofs. */
    public static String dpopProofFor(String method, String url, String accessToken, ECKey key, long iatEpochSeconds) {
        return signProof(dpopProofHeader(key), dpopProofClaims(method, url, accessToken, iatEpochSeconds), key);
    }

    /** {@code ath}: the base64url SHA-256 of the access token. */
    private static String athFor(String accessToken) {
        try {
            return Base64URL.encode(MessageDigest.getInstance("SHA-256")
                    .digest(accessToken.getBytes(StandardCharsets.UTF_8))).toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Everything a good token has except the user-id claim, so a test can leave out or change one thing. */
    public static JWTCreator.Builder baseToken(String subject) {
        return JWT.create()
                .withKeyId(KEY_ID)
                .withIssuer(ISSUER)
                // Auth0 lists the API and, when the app asked for the openid scope, its own userinfo endpoint too: two audiences, not one.
                .withAudience(AUDIENCE, ISSUER + "userinfo")
                .withSubject(subject)
                .withExpiresAt(new Date(System.currentTimeMillis() + 3_600_000));
    }

    public static String sign(JWTCreator.Builder token) {
        return sign(token, KEYS);
    }

    /** Signs with a key the service has never been told about, as a forger would. */
    public static String signWithAnotherKey(JWTCreator.Builder token) {
        return sign(token, newKeyPair());
    }

    private static String sign(JWTCreator.Builder token, KeyPair keys) {
        return token.sign(Algorithm.RSA256((RSAPublicKey) keys.getPublic(), (RSAPrivateKey) keys.getPrivate()));
    }

    private static KeyPair newKeyPair() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            return generator.generateKeyPair();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String startJwksServer() {
        RSAPublicKey key = (RSAPublicKey) KEYS.getPublic();
        String jwks = """
                {"keys":[{"kty":"RSA","use":"sig","alg":"RS256","kid":"%s","n":"%s","e":"%s"}]}"""
                .formatted(KEY_ID, base64Url(key.getModulus()), base64Url(key.getPublicExponent()));
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/.well-known/jwks.json", exchange -> {
                byte[] body = jwks.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
                exchange.close();
            });
            server.start();   // its threads are daemons: it ends with the test JVM
            return "http://127.0.0.1:" + server.getAddress().getPort() + "/.well-known/jwks.json";
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String base64Url(BigInteger number) {
        byte[] bytes = number.toByteArray();
        int start = bytes[0] == 0 ? 1 : 0;   // a positive number's leading sign byte is not part of the key
        return Base64.getUrlEncoder().withoutPadding().encodeToString(java.util.Arrays.copyOfRange(bytes, start, bytes.length));
    }
}
