package com.sadafm.userservice.support;

import com.nimbusds.jose.jwk.ECKey;
import com.sadafm.userservice.profile.domain.User;
import io.lettuce.core.api.StatefulRedisConnection;
import io.micronaut.core.type.Argument;
import io.micronaut.data.repository.CrudRepository;
import io.micronaut.http.HttpHeaders;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.MutableHttpRequest;
import io.micronaut.http.client.BlockingHttpClient;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.annotation.Client;
import io.micronaut.http.client.exceptions.HttpClientResponseException;
import io.micronaut.runtime.server.EmbeddedServer;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import io.micronaut.test.support.TestPropertyProvider;
import jakarta.inject.Inject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.TestInstance;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Shared plumbing for end-to-end tests: real PostgreSQL and Redis (Test Resources). Users are written as names ("alice"); {@link #id(String)}
 * turns each into a stable UUID, which is what the API works with, and {@link #token(String)} signs the bearer token that names them.
 * The request helpers below attach the DPoP proof that token needs: a Bearer token alone is refused since DPoP enforcement.
 */
// Not transactional: a test method would otherwise run in a transaction the HTTP server (another connection) can never see into.
@MicronautTest(transactional = false)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)   // a TestPropertyProvider needs it
public abstract class ApiTestBase implements TestPropertyProvider {

    protected static final Argument<Map<String, Object>> MAP = Argument.mapOf(String.class, Object.class);
    protected static final Argument<List<Map<String, Object>>> MAP_LIST = Argument.listOf(MAP);

    @Inject
    @Client("/")
    HttpClient httpClient;

    @Inject
    protected CrudRepository<User, UUID> userRepository;

    @Inject
    protected StatefulRedisConnection<String, String> redis;

    @Inject
    protected EmbeddedServer server;

    protected BlockingHttpClient http;

    @BeforeEach
    void setUpClient() {
        http = httpClient.toBlocking();
        userRepository.deleteAll();   // the other tables follow through ON DELETE CASCADE
        redis.sync().flushall();      // so no cached profile or graph outlives the rows it was built from
    }

    // ---- identities -------------------------------------------------------------------------------

    public static UUID id(String name) {
        return UUID.nameUUIDFromBytes(name.getBytes());
    }

    protected static String username(String name) {
        return name.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_.]", "_");
    }

    /** An Auth0-shaped access token (RS256, checked against the fake tenant's JWKS) for this user. */
    public static String token(String userName) {
        return FakeAuth0.tokenFor(id(userName));
    }

    /** Points the service at the fake Auth0 tenant instead of a real one. */
    @Override
    public Map<String, String> getProperties() {
        var props = new java.util.LinkedHashMap<>(FakeAuth0.properties());
        props.put("dpop.enabled", "true");
        return props;
    }

    // ---- requests ---------------------------------------------------------------------------------

    protected Map<String, Object> register(String name) {
        return register(name, "en");
    }

    protected Map<String, Object> register(String name, String nativeLanguage) {
        return http.retrieve(withDpop(HttpRequest.POST("/api/v1/users/me", Map.of(
                "username", username(name), "displayName", name, "countryCode", "MA", "nativeLanguage", nativeLanguage)), name), MAP);
    }

    protected Map<String, Object> get(String path, String asUser) {
        return http.retrieve(withDpop(HttpRequest.GET(path), asUser), MAP);
    }

    protected List<Map<String, Object>> getList(String path, String asUser) {
        return http.retrieve(withDpop(HttpRequest.GET(path), asUser), MAP_LIST);
    }

    protected HttpResponse<?> send(MutableHttpRequest<?> request, String asUser) {
        return http.exchange(withDpop(request, asUser));
    }

    protected Map<String, Object> post(String path, String asUser, Object body) {
        return http.retrieve(withDpop(HttpRequest.POST(path, body), asUser), MAP);
    }

    protected Map<String, Object> patch(String path, String asUser, Object body) {
        return http.retrieve(withDpop(HttpRequest.PATCH(path, body), asUser), MAP);
    }

    // ---- DPoP (RFC 9449) ----------------------------------------------------------------------------------
    // Since DPoP enforcement, a Bearer token alone is refused: every authenticated call must prove possession of the key its
    // token is bound to. The shared helpers attach a fresh proof, so the existing tests keep working unchanged; tests that need a
    // missing, stale or forged proof build the request by hand (see SecurityApiTest).

    /** The public URL of this test server: what a DPoP proof's {@code htu} must name. */
    protected String baseUrl() {
        return "http://localhost:" + server.getPort();
    }

    /**
     * Attaches a valid DPoP proof to this request for this user: a fresh P-256 key, an access token bound to it via
     * {@code cnf.jkt}, and a proof for this request's method and URL. A fresh key per call also means a fresh {@code jti}, so no
     * two calls share a proof.
     */
    protected <T> MutableHttpRequest<T> withDpop(MutableHttpRequest<T> request, String asUser) {
        ECKey key = FakeAuth0.newDpopKey();
        String accessToken = FakeAuth0.tokenFor(id(asUser), key);
        String proof = FakeAuth0.dpopProofFor(request.getMethod().name(), baseUrl() + request.getPath(), accessToken, key);
        return withDpop(request, accessToken, proof);
    }

    /** Attaches this access token and this proof, for tests that mint one or the other by hand. */
    protected <T> MutableHttpRequest<T> withDpop(MutableHttpRequest<T> request, String accessToken, String proof) {
        return request.header(HttpHeaders.AUTHORIZATION, "DPoP " + accessToken).header("DPoP", proof);
    }

    /** Exchanges this request with a valid DPoP proof for this user. */
    protected HttpResponse<?> sendWithDpop(MutableHttpRequest<?> request, String asUser) {
        return http.exchange(withDpop(request, asUser));
    }

    protected static String userPath(String name, String suffix) {
        return "/api/v1/users/" + id(name) + suffix;
    }

    protected HttpResponse<?> follow(String who, String target) {
        return send(HttpRequest.POST(userPath(target, "/follow"), ""), who);
    }

    protected HttpResponse<?> unfollow(String who, String target) {
        return send(HttpRequest.DELETE(userPath(target, "/follow")), who);
    }

    protected HttpResponse<?> block(String who, String target) {
        return send(HttpRequest.POST(userPath(target, "/block"), ""), who);
    }

    protected Map<String, Object> social(String viewer, String target) {
        return get(userPath(target, "/social"), viewer);
    }

    /** The ids on one page of a follower or following list, in the order they came. */
    @SuppressWarnings("unchecked")
    protected List<String> listedIds(Map<String, Object> page) {
        return ((List<Map<String, Object>>) page.get("content")).stream().map(user -> (String) user.get("id")).toList();
    }

    protected static List<String> ids(String... names) {
        return java.util.Arrays.stream(names).map(name -> id(name).toString()).toList();
    }

    // ---- assertions -------------------------------------------------------------------------------

    /** @param code expected problem code, or null to only check status and content type */
    protected Map<String, Object> assertProblem(HttpStatus status, String code, Runnable call) {
        var ex = assertThrows(HttpClientResponseException.class, call::run);
        assertEquals(status, ex.getStatus());
        assertEquals("application/problem+json", ex.getResponse().getContentType().orElseThrow().toString());
        Map<String, Object> problem = ex.getResponse().getBody(MAP).orElseThrow();
        if (code != null) {
            assertEquals("urn:SadaFM:user:problem:" + code, problem.get("type"), problem.toString());
        }
        assertEquals(status.getCode(), problem.get("status"));
        return problem;
    }

    /** Polls until the condition holds, failing after {@code timeoutMillis}. */
    protected static void await(String what, long timeoutMillis, BooleanSupplier condition) {
        long deadline = System.currentTimeMillis() + timeoutMillis;
        while (!condition.getAsBoolean()) {
            if (System.currentTimeMillis() > deadline) {
                throw new AssertionError("Timed out waiting for: " + what);
            }
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError("Interrupted while waiting for: " + what, e);
            }
        }
    }
}
