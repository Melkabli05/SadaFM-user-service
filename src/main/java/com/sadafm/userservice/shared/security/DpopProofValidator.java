package com.sadafm.userservice.shared.security;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.JWSObject;
import com.nimbusds.jose.JWSVerifier;
import com.nimbusds.jose.crypto.ECDSAVerifier;
import com.nimbusds.jose.crypto.Ed25519Verifier;
import com.nimbusds.jose.crypto.RSASSAVerifier;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.OctetKeyPair;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.util.Base64URL;
import com.nimbusds.jose.util.JSONObjectUtils;
import io.lettuce.core.LettuceFutures;
import io.lettuce.core.RedisFuture;
import io.lettuce.core.SetArgs;
import io.lettuce.core.api.StatefulRedisConnection;
import io.micronaut.context.annotation.Requires;
import io.micronaut.http.HttpHeaders;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.server.util.HttpHostResolver;
import io.micronaut.security.token.Claims;
import io.micronaut.security.token.jwt.validator.GenericJwtClaimsValidator;
import jakarta.inject.Singleton;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.ParseException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * DPoP proof verification (RFC 9449), enforced on every authenticated call.
 *
 * <p>Hook point: a {@link GenericJwtClaimsValidator}, like the sibling {@code UserIdClaimValidator}. Micronaut Security's JWT validator
 * runs it after the access token's own RS256 signature, issuer, audience and expiry have already passed, and before any controller
 * runs, so this class checks only the proof and the binding between the two tokens. Returning {@code false} rejects the token with
 * 401. Anonymous routes (the public avatar picture, the health probes) never reach this validator.
 *
 * <p>Checks, in order; any failure rejects the request. The proof's signature is verified before any of its claims are trusted, and
 * the replay claim in Redis is last, so only a proof that passed everything else spends a write:
 * <ol>
 *   <li>the {@code Authorization} scheme is {@code DPoP} (a {@code Bearer} token is rejected, including a DPoP-bound token sent as
 *       {@code Bearer} — RFC 9449 section 7.2);</li>
 *   <li>exactly one {@code DPoP} header, parsing as a single JWT (three parts);</li>
 *   <li>header {@code typ} is {@code dpop+jwt};</li>
 *   <li>{@code alg} is a registered asymmetric algorithm on the allowed list, never {@code none} and never a symmetric (HMAC) one;</li>
 *   <li>the header's {@code jwk} carries no private key material;</li>
 *   <li>the proof's signature verifies with that {@code jwk};</li>
 *   <li>the required claims are present: {@code jti}, {@code htm}, {@code htu}, {@code iat}, {@code ath};</li>
 *   <li>{@code htm} is this request's method, exactly;</li>
 *   <li>{@code htu} is this request's URI, ignoring query and fragment (see the note on the public host below);</li>
 *   <li>{@code iat} is fresh: no more than {@code dpop.max-proof-age} old, no more than {@code dpop.future-leeway} in the future;</li>
 *   <li>{@code ath} is the base64url SHA-256 of the access token that arrived in the {@code Authorization} header;</li>
 *   <li>the access token's {@code cnf.jkt} equals the RFC 7638 SHA-256 thumbprint of the proof's {@code jwk} — the binding that makes
 *       the proof worth anything. A token with no {@code cnf.jkt} at all is rejected;</li>
 *   <li>{@code jti} has not been seen before: claimed atomically in Redis ({@code SET ... NX EX}) under
 *       {@code user:dpop:jti:<jti>}. Both services share one Upstash instance, hence the {@code user:} prefix of this service.</li>
 * </ol>
 *
 * <p>Which URI the proof is checked against. The browser signs the <em>public</em> URL ({@code https://sadafm.com/api/...}), but this
 * service sits behind Vercel rewrites and the Render origin, so the request arrives with an internal host. The expected URI is
 * therefore built from {@link HttpHostResolver}, Micronaut's own public-host resolution ({@code DefaultHttpHostResolver} plus
 * {@code ProxyHeaderParser}): the {@code Forwarded} header first, then {@code X-Forwarded-Host} / {@code X-Forwarded-Proto} /
 * {@code X-Forwarded-Port}, then the {@code Host} header, then the request URI, then the embedded server. No
 * {@code micronaut.server.host-resolution} configuration is needed for that — it is the framework default. This relies on two
 * deployment facts: Vercel forwards the original host and proto ({@code X-Forwarded-Host: sadafm.com},
 * {@code X-Forwarded-Proto: https}) when it rewrites {@code /api/*} to the Render origin, and no proxy in front rewrites the path
 * (the proof's {@code htu} path must be the path this service routes). If a proxy ever stops forwarding the host, legitimate proofs
 * fail closed with 401 — visible, never a bypass. The comparison lowercases scheme and host, drops default ports (80/443) and resolves
 * dot segments, so only the host, port and path have to match.
 *
 * <p>Freshness window. Proofs are minted per request by the Auth0 SPA SDK, so 60 seconds old is already generous; the 30-second future
 * leeway absorbs clock skew between the browser and this service. The Redis claim lives 300 seconds, longer than the freshness window,
 * so a proof is rejected by its {@code iat} before its claim could expire.
 *
 * <p>No nonce flow: this service never sends a {@code DPoP-Nonce} challenge, so no {@code nonce} claim is expected or checked.
 */
@Singleton
@Requires(property = "dpop.enabled", value = "true")
@RequiredArgsConstructor
class DpopProofValidator implements GenericJwtClaimsValidator<HttpRequest<?>> {

    private static final Logger LOG = LoggerFactory.getLogger(DpopProofValidator.class);

    /** Redis keys claimed by a proof. Both services share one Upstash instance, hence the {@code user:} prefix of this service. */
    static final String JTI_KEY_PREFIX = "user:dpop:jti:";

    /** How long the Redis replay claim may take. Same bound as {@code RedisRepository.TIMEOUT}; duplicated, not referenced, because
     * config classes may not depend on the repository package (see ArchitectureTest). A slow Redis fails the request, never the proof. */
    private static final Duration REDIS_TIMEOUT = Duration.ofSeconds(2);

    /** A {@code jti} longer than this is rejected outright, so a hostile proof cannot make Redis store an unbounded key. */
    private static final int MAX_JTI_LENGTH = 256;

    /** Symmetric algorithms prove nothing about a key: anyone with the shared secret could mint such a proof. */
    private static final Set<String> SYMMETRIC_ALGORITHMS = Set.of("HS256", "HS384", "HS512");

    private final DpopProperties properties;
    private final StatefulRedisConnection<String, String> redis;
    private final HttpHostResolver httpHostResolver;

    @Override
    public boolean validate(Claims claims, HttpRequest<?> request) {
        if (request == null) {
            return false;
        }
        try {
            return validateProof(claims, request);
        } catch (Exception e) {
            // Every failure mode is a rejection; the reason is logged, never any token or proof material.
            LOG.debug("DPoP proof rejected: {}", e.toString());
            return false;
        }
    }

    private boolean validateProof(Claims claims, HttpRequest<?> request) throws ParseException, JOSEException {
        // 1. The access token must arrive as DPoP, not Bearer.
        String accessToken = accessToken(request);
        if (accessToken == null) {
            LOG.debug("DPoP proof rejected: authorization scheme is not DPoP");
            return false;
        }

        // 2. Exactly one DPoP header, parsing as a single JWT.
        List<String> proofs = request.getHeaders().getAll("DPoP");
        if (proofs.size() != 1 || proofs.get(0).isBlank()) {
            LOG.debug("DPoP proof rejected: expected exactly one DPoP header");
            return false;
        }
        JWSObject proof = JWSObject.parse(proofs.get(0).trim());

        // 3. Header type (JOSEObjectType.equals is case-insensitive).
        JWSHeader header = proof.getHeader();
        if (!new JOSEObjectType("dpop+jwt").equals(header.getType())) {
            LOG.debug("DPoP proof rejected: typ is not dpop+jwt");
            return false;
        }

        // 4. Algorithm: registered, asymmetric, allowed — never none, never HMAC.
        JWSAlgorithm alg = header.getAlgorithm();
        if (alg == null || "none".equalsIgnoreCase(alg.getName()) || SYMMETRIC_ALGORITHMS.contains(alg.getName())
                || !allowedAlgorithms().contains(alg.getName())) {
            LOG.debug("DPoP proof rejected: alg is not an allowed asymmetric algorithm");
            return false;
        }

        // 5. The proof's key must be public-only: a proof that ships its own private key proves nothing and leaks it.
        JWK jwk = header.getJWK();
        if (jwk == null || jwk.isPrivate()) {
            LOG.debug("DPoP proof rejected: header jwk is missing or carries private key material");
            return false;
        }

        // 6. The signature must verify with that key. The proof is self-signed; trust comes from the binding in step 11.
        JWSVerifier verifier = verifierFor(alg, jwk);
        if (verifier == null || !proof.verify(verifier)) {
            LOG.debug("DPoP proof rejected: signature does not verify with the header jwk");
            return false;
        }

        // 7. Required claims, with the types the checks below need.
        Map<String, Object> proofClaims = JSONObjectUtils.parse(proof.getPayload().toString());
        String jti = stringClaim(proofClaims, "jti");
        String htm = stringClaim(proofClaims, "htm");
        String htu = stringClaim(proofClaims, "htu");
        String ath = stringClaim(proofClaims, "ath");
        Object iatValue = proofClaims.get("iat");
        if (jti == null || jti.isBlank() || jti.length() > MAX_JTI_LENGTH
                || htm == null || htu == null || ath == null || !(iatValue instanceof Number)) {
            LOG.debug("DPoP proof rejected: a required claim is missing or mistyped");
            return false;
        }
        long iat = ((Number) iatValue).longValue();

        // 8. The proof is for this method.
        if (!htm.equals(request.getMethod().name())) {
            LOG.debug("DPoP proof rejected: htm is not this request's method");
            return false;
        }

        // 9. The proof is for this URI (public host, ignoring query and fragment).
        String expectedHtu = expectedHtu(request);
        if (!uriEquals(htu, expectedHtu)) {
            LOG.debug("DPoP proof rejected: htu is not this request's URI");
            return false;
        }

        // 10. The proof is fresh.
        long now = Instant.now().getEpochSecond();
        if (iat < now - properties.maxProofAge().getSeconds() || iat > now + properties.futureLeeway().getSeconds()) {
            LOG.debug("DPoP proof rejected: iat is stale or too far in the future");
            return false;
        }

        // 11. The proof is bound to this access token.
        if (!athMatches(ath, accessToken)) {
            LOG.debug("DPoP proof rejected: ath is not the hash of the access token");
            return false;
        }

        // 12. The access token is bound to the proof's key.
        if (!cnfMatches(claims, jwk)) {
            LOG.debug("DPoP proof rejected: cnf.jkt is not the thumbprint of the proof's jwk");
            return false;
        }

        // 13. The proof has not been used before.
        if (!claimJti(jti)) {
            LOG.debug("DPoP proof rejected: jti was already claimed or Redis did not answer in time");
            return false;
        }
        return true;
    }

    /** The raw access token, or null unless the request carries exactly one {@code Authorization: DPoP <token>} header. */
    private static String accessToken(HttpRequest<?> request) {
        List<String> authorization = request.getHeaders().getAll(HttpHeaders.AUTHORIZATION);
        if (authorization.size() != 1) {
            return null;
        }
        String value = authorization.get(0);
        int space = value.indexOf(' ');
        if (space <= 0 || !"DPoP".equalsIgnoreCase(value.substring(0, space))) {
            return null;
        }
        String token = value.substring(space + 1);
        return token.isBlank() || token.contains(" ") || token.contains("\t") ? null : token;
    }

    /** The allowed algorithms, defaulting to ES256 when the property is absent or empty. */
    private Set<String> allowedAlgorithms() {
        List<String> configured = properties.allowedAlgorithms();
        return configured == null || configured.isEmpty() ? Set.of("ES256") : Set.copyOf(configured);
    }

    /**
     * The verifier for this algorithm and key type. An ES256 proof must use a P-256 key (and likewise ES384/P-384, ES512/P-521):
     * a key on another curve cannot have produced a valid signature for that algorithm, so it is refused here rather than left to the
     * verifier. Returns null for a key type no verifier exists for.
     */
    private static JWSVerifier verifierFor(JWSAlgorithm alg, JWK jwk) throws JOSEException {
        if (jwk instanceof ECKey ecKey) {
            Curve expected = switch (alg.getName()) {
                case "ES256" -> Curve.P_256;
                case "ES384" -> Curve.P_384;
                case "ES512" -> Curve.P_521;
                case "ES256K" -> Curve.SECP256K1;
                default -> null;
            };
            if (expected != null && !expected.equals(ecKey.getCurve())) {
                return null;
            }
            return new ECDSAVerifier(ecKey);
        }
        if (jwk instanceof RSAKey rsaKey) {
            return new RSASSAVerifier(rsaKey);
        }
        if (jwk instanceof OctetKeyPair octetKeyPair) {
            // Nimbus ships a verifier for Ed25519 only; an Ed448 key has none, so it cannot prove anything here.
            if (!Curve.Ed25519.equals(octetKeyPair.getCurve())) {
                return null;
            }
            return new Ed25519Verifier(octetKeyPair);
        }
        return null;
    }

    /** The URI this request was made to, as the browser saw it: the public host resolved from the forwarded headers, plus the path. */
    private String expectedHtu(HttpRequest<?> request) {
        String rawPath = request.getUri().getRawPath();
        String path = rawPath != null ? rawPath : request.getPath();
        return httpHostResolver.resolve(request) + path;
    }

    /**
     * Compares two URIs after stripping query and fragment, lowercasing scheme and host, dropping default ports and resolving dot
     * segments. Anything unparsable, or a different host, port or path, does not match.
     */
    private static boolean uriEquals(String first, String second) {
        String a = normalizedUri(first);
        String b = normalizedUri(second);
        return a != null && a.equals(b);
    }

    private static String normalizedUri(String value) {
        try {
            URI uri = new URI(value);
            if (uri.getScheme() == null || uri.getHost() == null) {
                return null;
            }
            String scheme = uri.getScheme().toLowerCase(Locale.ROOT);
            String host = uri.getHost().toLowerCase(Locale.ROOT);
            int port = uri.getPort();
            if (("https".equals(scheme) && port == 443) || ("http".equals(scheme) && port == 80)) {
                port = -1;
            }
            String path = uri.normalize().getRawPath();
            return scheme + "://" + host + (port == -1 ? "" : ":" + port) + (path == null ? "" : path);
        } catch (URISyntaxException e) {
            return null;
        }
    }

    /** Whether {@code ath} is the base64url SHA-256 of the access token, compared in constant time. */
    private static boolean athMatches(String ath, String accessToken) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(accessToken.getBytes(StandardCharsets.UTF_8));
            String expected = Base64URL.encode(digest).toString();
            return MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8), ath.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Whether the access token's {@code cnf.jkt} is the RFC 7638 thumbprint of the proof's key. A token with no {@code cnf} claim at
     * all is rejected: an unbound token must not pass as a bound one.
     */
    private static boolean cnfMatches(Claims claims, JWK jwk) throws ParseException, JOSEException {
        Object cnf = claims.get("cnf");
        Map<String, Object> cnfMap;
        if (cnf instanceof Map<?, ?> map) {
            @SuppressWarnings("unchecked")
            Map<String, Object> typed = (Map<String, Object>) map;
            cnfMap = typed;
        } else if (cnf instanceof String json) {
            cnfMap = JSONObjectUtils.parse(json);
        } else {
            return false;
        }
        Object jkt = cnfMap.get("jkt");
        if (!(jkt instanceof String jktString) || jktString.isBlank()) {
            return false;
        }
        String thumbprint = jwk.computeThumbprint().toString();
        return MessageDigest.isEqual(thumbprint.getBytes(StandardCharsets.UTF_8), jktString.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Atomically claims this {@code jti} in Redis: {@code SET key 1 NX EX <ttl>}. The key already existing means the proof was
     * replayed. A Redis that does not answer within the timeout fails the request rather than the check.
     */
    private boolean claimJti(String jti) {
        RedisFuture<String> claimed = redis.async()
                .set(JTI_KEY_PREFIX + jti, "1", SetArgs.Builder.nx().ex(properties.jtiTtl().getSeconds()));
        if (!LettuceFutures.awaitAll(REDIS_TIMEOUT, claimed)) {
            return false;
        }
        return "OK".equals(claimed.toCompletableFuture().getNow(null));
    }

    private static String stringClaim(Map<String, Object> claims, String name) {
        Object value = claims.get(name);
        return value instanceof String text ? text : null;
    }
}
