package com.sadafm.userservice;

import com.auth0.jwt.JWT;
import com.auth0.jwt.JWTCreator;
import com.auth0.jwt.algorithms.Algorithm;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.jwk.ECKey;
import com.sadafm.userservice.support.ApiTestBase;
import com.sadafm.userservice.support.FakeAuth0;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.client.exceptions.HttpClientResponseException;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Secure by default: every API call needs an Auth0 access token. The service checks its RS256 signature against the tenant's JWKS, its
 * issuer, its audience, its expiry, and that it names the user by a UUID in the custom claim. All of that is configuration of Micronaut
 * Security; these tests make sure it stays switched on and pointed at the right things.
 *
 * <p>Since DPoP enforcement (RFC 9449), a Bearer token alone is never enough: the token must arrive as {@code Authorization: DPoP}
 * with a valid proof in the {@code DPoP} header, bound to the token by {@code cnf.jkt} and to this request by {@code htm} and
 * {@code htu}. The tests below pin both the acceptance and every refusal.
 */
class SecurityApiTest extends ApiTestBase {

    private static final String SOMEONE = "alice";

    private int statusWith(String bearer) {
        var request = bearer == null ? HttpRequest.GET("/api/v1/users/me") : HttpRequest.GET("/api/v1/users/me").bearerAuth(bearer);
        return assertThrows(HttpClientResponseException.class, () -> http.exchange(request)).getStatus().getCode();
    }

    private static JWTCreator.Builder good() {
        return FakeAuth0.baseToken("auth0|" + id(SOMEONE)).withClaim(FakeAuth0.USER_ID_CLAIM, id(SOMEONE).toString());
    }

    @Test
    void anAuth0TokenIsAcceptedAndNamesTheCallerByItsUserIdClaimNotBySub() {
        register(SOMEONE);
        register("bob");

        assertEquals(id(SOMEONE).toString(), get("/api/v1/users/me", SOMEONE).get("id"));
        assertEquals(id("bob").toString(), get("/api/v1/users/me", "bob").get("id"));
        // The subject is "auth0|<uuid>", which is not a UUID: only the custom claim decides who the caller is.
        assertEquals(HttpStatus.OK, sendWithDpop(HttpRequest.GET("/api/v1/users/me"), SOMEONE).status());
    }

    @Test
    void aBearerTokenIsRefusedEvenWhenItCarriesACnfClaim() {
        ECKey key = FakeAuth0.newDpopKey();
        assertEquals(401, statusWith(FakeAuth0.tokenFor(id(SOMEONE), key)), "a DPoP-bound token sent as Bearer");
        assertEquals(401, statusWith(token(SOMEONE)), "a plain Bearer token, with no proof at all");
        assertEquals(401, assertThrows(HttpClientResponseException.class,
                () -> http.exchange(HttpRequest.GET("/api/v1/notifications/stream").bearerAuth(token(SOMEONE))))
                .getStatus().getCode(), "SSE stream rejects Bearer token without DPoP proof");
    }

    @Test
    void aValidProofIsAccepted() {
        register(SOMEONE);
        assertEquals(HttpStatus.OK, sendWithDpop(HttpRequest.GET("/api/v1/users/me"), SOMEONE).status());
    }

    @Test
    void aProofForAnotherRequestIsRefused() {
        register(SOMEONE);
        ECKey key = FakeAuth0.newDpopKey();
        String accessToken = FakeAuth0.tokenFor(id(SOMEONE), key);
        String url = baseUrl() + "/api/v1/users/me";
        long now = Instant.now().getEpochSecond();

        assert401WithProof(accessToken, FakeAuth0.dpopProofFor("POST", url, accessToken, key), "wrong htm");
        assert401WithProof(accessToken, FakeAuth0.dpopProofFor("GET", "https://evil.example.com/api/v1/users/me", accessToken, key),
                "wrong htu");
        assert401WithProof(accessToken, FakeAuth0.dpopProofFor("GET", url, "not-the-token-that-was-sent", key), "wrong ath");
        assert401WithProof(accessToken, FakeAuth0.dpopProofFor("GET", url, accessToken, key, now - 120), "stale iat");
        assert401WithProof(accessToken, FakeAuth0.dpopProofFor("GET", url, accessToken, key, now + 120), "iat in the future");
    }

    @Test
    void aProofCannotBeReused() {
        register(SOMEONE);
        ECKey key = FakeAuth0.newDpopKey();
        String accessToken = FakeAuth0.tokenFor(id(SOMEONE), key);
        String proof = FakeAuth0.dpopProofFor("GET", baseUrl() + "/api/v1/users/me", accessToken, key);

        assertEquals(HttpStatus.OK, http.exchange(withDpop(HttpRequest.GET("/api/v1/users/me"), accessToken, proof)).status());
        assertEquals(401, assertThrows(HttpClientResponseException.class,
                        () -> http.exchange(withDpop(HttpRequest.GET("/api/v1/users/me"), accessToken, proof)))
                .getStatus().getCode(), "the same jti twice is a replay");
    }

    @Test
    void aProofSignedWithAnotherKeyIsRefused() {
        register(SOMEONE);
        ECKey bound = FakeAuth0.newDpopKey();
        ECKey other = FakeAuth0.newDpopKey();
        String accessToken = FakeAuth0.tokenFor(id(SOMEONE), bound);
        String url = baseUrl() + "/api/v1/users/me";

        // Well-formed and validly signed, but with a key the token is not bound to: cnf.jkt names the other key.
        assert401WithProof(accessToken, FakeAuth0.dpopProofFor("GET", url, accessToken, other), "cnf.jkt names another key");
        // And a proof whose header names the bound key but was signed with another key: the signature itself fails.
        assert401WithProof(accessToken, FakeAuth0.signProof(FakeAuth0.dpopProofHeader(bound),
                FakeAuth0.dpopProofClaims("GET", url, accessToken), other), "signed with a key that is not the one in the header");
    }

    @Test
    void aProofWithTheWrongTypeOrAlgorithmIsRefused() {
        register(SOMEONE);
        ECKey key = FakeAuth0.newDpopKey();
        String accessToken = FakeAuth0.tokenFor(id(SOMEONE), key);
        Map<String, Object> claims = FakeAuth0.dpopProofClaims("GET", baseUrl() + "/api/v1/users/me", accessToken);

        JWSHeader wrongType = new JWSHeader.Builder(JWSAlgorithm.ES256).type(JOSEObjectType.JWT).jwk(key.toPublicJWK()).build();
        assert401WithProof(accessToken, FakeAuth0.signProof(wrongType, claims, key), "typ is not dpop+jwt");

        assert401WithProof(accessToken, FakeAuth0.unsignedProof(key, claims), "alg none is never accepted");
    }

    @Test
    void thePublicAvatarAndTheHealthProbesStillAnswerWithoutAToken() {
        register(SOMEONE);
        // No picture was uploaded, so the controller answers 404: the request got past security without a token.
        assertEquals(HttpStatus.NOT_FOUND, assertThrows(HttpClientResponseException.class,
                        () -> http.exchange(HttpRequest.GET("/api/v1/users/" + id(SOMEONE) + "/avatar/1"))).getStatus(),
                "the avatar picture is public");
    }

    /** Exchanges this GET with this token and proof, expecting a 401. */
    private void assert401WithProof(String accessToken, String proof, String why) {
        assertEquals(401, assertThrows(HttpClientResponseException.class,
                        () -> http.exchange(withDpop(HttpRequest.GET("/api/v1/users/me"), accessToken, proof)))
                .getStatus().getCode(), why);
    }

    @Test
    void callsWithoutAValidTokenAreRefused() {
        register(SOMEONE);

        assertEquals(401, statusWith(null), "no token");
        assertEquals(401, statusWith("not-a-jwt"));
        assertEquals(401, statusWith(FakeAuth0.signWithAnotherKey(good())), "signed with a key that is not in the tenant's JWKS");
        assertEquals(401, statusWith(FakeAuth0.sign(good().withAudience("https://some-other-api"))), "issued for another API");
        assertEquals(401, statusWith(FakeAuth0.sign(good().withIssuer("https://evil.example.com/"))), "issued by someone else");
        assertEquals(401, statusWith(FakeAuth0.sign(good().withExpiresAt(new Date(System.currentTimeMillis() - 60_000)))), "expired");
        assertEquals(401, statusWith(FakeAuth0.sign(FakeAuth0.baseToken("auth0|" + id(SOMEONE)))), "no user-id claim");
        assertEquals(401, statusWith(FakeAuth0.sign(FakeAuth0.baseToken("auth0|x").withClaim(FakeAuth0.USER_ID_CLAIM, "alice"))),
                "a user-id claim that is not a UUID");
        assertEquals(401, statusWith(JWT.create().withIssuer(FakeAuth0.ISSUER).withAudience(FakeAuth0.AUDIENCE)
                        .withClaim(FakeAuth0.USER_ID_CLAIM, id(SOMEONE).toString()).withExpiresAt(new Date(System.currentTimeMillis() + 60_000))
                        .sign(Algorithm.HMAC256("a-shared-secret-a-shared-secret-0123456789"))),
                "an HS256 token: a symmetric secret must not be accepted where only the tenant's public key is trusted");
    }

    @Test
    void everyEndpointRequiresAToken() {
        for (HttpRequest<?> request : List.of(
                HttpRequest.POST("/api/v1/users/me", Map.of()),
                HttpRequest.PATCH("/api/v1/users/me", Map.of()),
                HttpRequest.GET("/api/v1/users/" + UUID.randomUUID()),
                HttpRequest.POST("/api/v1/users/batch", Map.of("ids", List.of(UUID.randomUUID()))),
                HttpRequest.GET("/api/v1/users/search?q=a"),
                HttpRequest.GET("/api/v1/users/matchmaking"),
                HttpRequest.POST("/api/v1/users/" + UUID.randomUUID() + "/follow", ""),
                HttpRequest.GET("/api/v1/users/" + UUID.randomUUID() + "/followers"),
                HttpRequest.POST("/api/v1/users/" + UUID.randomUUID() + "/block", ""),
                HttpRequest.GET("/api/v1/users/me/blocks"),
                HttpRequest.GET("/api/v1/notifications"),
                HttpRequest.GET("/api/v1/notifications/unread-count"),
                HttpRequest.GET("/api/v1/notifications/stream"),
                HttpRequest.PATCH("/api/v1/notifications/" + UUID.randomUUID() + "/read", ""),
                HttpRequest.POST("/api/v1/notifications/mark-all-read", ""),
                HttpRequest.POST("/api/v1/notifications/push-subscriptions", Map.of()),
                HttpRequest.DELETE("/api/v1/notifications/push-subscriptions"))) {
            assertEquals(HttpStatus.UNAUTHORIZED,
                    assertThrows(HttpClientResponseException.class, () -> http.exchange(request)).getStatus(), request.getUri().toString());
        }
    }

    @Test
    void healthProbesAnswerWithoutATokenAndHideTheDetails() {
        String liveness = http.retrieve(HttpRequest.GET("/health/liveness"));
        assertTrue(liveness.contains("UP"), liveness);
        String readiness = http.retrieve(HttpRequest.GET("/health/readiness"));
        assertTrue(readiness.contains("UP") && !readiness.contains("jdbc"), readiness);
    }
}
