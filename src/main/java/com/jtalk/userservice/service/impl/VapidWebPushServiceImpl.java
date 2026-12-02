package com.sadafm.userservice.service.impl;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.ECDSASigner;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.util.Base64URL;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sadafm.userservice.config.NotificationProperties;
import com.sadafm.userservice.domain.entity.PushSubscription;
import com.sadafm.userservice.domain.enums.NotificationType;
import com.sadafm.userservice.dto.response.NotificationResponse;
import com.sadafm.userservice.repository.PushSubscriptionRepository;
import com.sadafm.userservice.service.WebPushService;
import io.micronaut.core.annotation.Nullable;
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.serde.ObjectMapper;
import jakarta.inject.Inject;
import jakarta.inject.Named;
import jakarta.inject.Singleton;
import lombok.extern.slf4j.Slf4j;

import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.math.BigInteger;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.AlgorithmParameters;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.SecureRandom;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECParameterSpec;
import java.security.spec.ECPoint;
import java.security.spec.ECPublicKeySpec;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Semaphore;

/**
 * RFC 8291 ({@code aes128gcm}) + RFC 8292 (VAPID ES256) Web Push sender running on Micronaut's Virtual Thread
 * executor, bounded by a {@link Semaphore} (default 16) so 500-follower bursts never exhaust memory on 512MB RAM.
 */
@Singleton
@Slf4j
class VapidWebPushServiceImpl implements WebPushService {

    interface PushHttpTransport {
        int send(URI endpoint, byte[] body, String vapidAuthorizationHeader) throws IOException, InterruptedException;
    }

    private static final int RECORD_SIZE = 4096;
    private static final int AUTH_SECRET_LENGTH = 16;
    private static final int SALT_LENGTH = 16;
    private static final int P256_UNCOMPRESSED_LENGTH = 65;
    private static final int P256_COORD_LENGTH = 32;
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(5);
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(8);
    private static final byte[] INFO_KEY_PREFIX = "WebPush: info\0".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] INFO_CEK = "Content-Encoding: aes128gcm\0\1".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] INFO_NONCE = "Content-Encoding: nonce\0\1".getBytes(StandardCharsets.US_ASCII);

    private static final ECParameterSpec P256_SPEC = createP256Spec();
    private static final SecureRandom RANDOM = new SecureRandom();

    private final PushSubscriptionRepository subscriptions;
    private final NotificationProperties properties;
    private final ObjectMapper objectMapper;
    private final ExecutorService blockingExecutor;
    private final Semaphore concurrencyLimiter;
    private final PushHttpTransport transport;
    @Nullable
    private final ECKey vapidSigningKey;
    @Nullable
    private final String vapidPublicKeyHeader;

    @Inject
    VapidWebPushServiceImpl(
            PushSubscriptionRepository subscriptions,
            NotificationProperties properties,
            ObjectMapper objectMapper,
            @Named(TaskExecutors.BLOCKING) ExecutorService blockingExecutor) {
        this(subscriptions, properties, objectMapper, blockingExecutor, defaultTransport());
    }

    VapidWebPushServiceImpl(
            PushSubscriptionRepository subscriptions,
            NotificationProperties properties,
            ObjectMapper objectMapper,
            ExecutorService blockingExecutor,
            PushHttpTransport transport) {
        this.subscriptions = subscriptions;
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.blockingExecutor = blockingExecutor;
        this.concurrencyLimiter = new Semaphore(Math.max(1, properties.maxPushConcurrency()));
        this.transport = transport;
        this.vapidSigningKey = parseVapidKey(properties.vapidPublicKey(), properties.vapidPrivateKey());
        this.vapidPublicKeyHeader = properties.vapidPublicKey() == null || properties.vapidPublicKey().isBlank()
                ? null
                : properties.vapidPublicKey().trim();
    }

    @Override
    public void sendBatch(Map<UUID, NotificationResponse> notificationsByRecipient) {
        if (notificationsByRecipient.isEmpty() || vapidSigningKey == null || vapidPublicKeyHeader == null) {
            return;
        }
        List<PushSubscription> targets = subscriptions.findByUserIdIn(notificationsByRecipient.keySet());
        if (targets.isEmpty()) {
            return;
        }
        blockingExecutor.execute(() -> deliverAll(targets, notificationsByRecipient));
    }

    private void deliverAll(List<PushSubscription> targets, Map<UUID, NotificationResponse> notificationsByRecipient) {
        Set<String> staleEndpoints = ConcurrentHashMap.newKeySet();
        List<CompletableFuture<Void>> futures = new ArrayList<>(targets.size());
        for (PushSubscription subscription : targets) {
            NotificationResponse payload = notificationsByRecipient.get(subscription.userId());
            if (payload == null) {
                continue;
            }
            futures.add(CompletableFuture.runAsync(
                    () -> deliverSingle(subscription, payload, staleEndpoints),
                    blockingExecutor));
        }
        if (!futures.isEmpty()) {
            CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new)).join();
        }
        if (!staleEndpoints.isEmpty()) {
            try {
                int removed = subscriptions.deleteByEndpointIn(staleEndpoints);
                log.info("Removed {} stale push subscription(s) after 404/410 response", removed);
            } catch (RuntimeException e) {
                log.warn("Failed to remove stale push subscriptions", e);
            }
        }
    }

    private void deliverSingle(PushSubscription subscription, NotificationResponse notification, Set<String> staleEndpoints) {
        boolean acquired = false;
        try {
            concurrencyLimiter.acquire();
            acquired = true;

            URI endpoint = URI.create(subscription.endpoint());
            byte[] encrypted = encryptPayload(
                    buildAngularPushPayload(notification),
                    subscription.p256dhKey(),
                    subscription.authSecret());
            String authHeader = buildVapidAuthorizationHeader(endpoint);
            int status = transport.send(endpoint, encrypted, authHeader);
            if (status == 404 || status == 410) {
                staleEndpoints.add(subscription.endpoint());
            } else if (status >= 400) {
                log.debug("Web Push delivery to {} returned HTTP {}", endpoint.getHost(), status);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            log.debug("Web Push delivery failed for subscription {}: {}", subscription.id(), e.toString());
        } finally {
            if (acquired) {
                concurrencyLimiter.release();
            }
        }
    }

    byte[] buildAngularPushPayload(NotificationResponse notification) throws IOException {
        String deepLink = deepLinkFor(notification);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("notificationId", notification.id().toString());
        data.put("type", notification.type().name());
        if (notification.referenceId() != null) {
            data.put("referenceId", notification.referenceId().toString());
        }
        data.put("onActionClick", Map.of(
                "default", Map.of(
                        "operation", "navigateLastFocusedOrOpen",
                        "url", deepLink)));

        Map<String, Object> notificationBody = new LinkedHashMap<>();
        notificationBody.put("title", notification.title() != null ? notification.title() : "SadaFM");
        notificationBody.put("body", notification.body() != null ? notification.body() : "");
        notificationBody.put("icon", "/icons/icon-192x192.png");
        notificationBody.put("badge", "/icons/icon-192x192.png");
        notificationBody.put("tag", notification.type().name() + "-" + (notification.referenceId() != null ? notification.referenceId() : notification.id()));
        notificationBody.put("data", data);

        return objectMapper.writeValueAsBytes(Map.of("notification", notificationBody));
    }

    private static String deepLinkFor(NotificationResponse notification) {
        if (notification.type() == NotificationType.NEW_FOLLOWER) {
            return "/people";
        }
        return notification.referenceId() != null ? "/room/" + notification.referenceId() : "/rooms";
    }

    String buildVapidAuthorizationHeader(URI endpoint) throws JOSEException {
        String audience = endpoint.getScheme() + "://" + endpoint.getAuthority();
        Instant now = Instant.now();
        JWTClaimsSet claims = new JWTClaimsSet.Builder()
                .audience(audience)
                .expirationTime(Date.from(now.plusSeconds(12 * 3600L)))
                .subject(properties.vapidSubject())
                .build();
        JWSHeader header = new JWSHeader.Builder(JWSAlgorithm.ES256).type(JOSEObjectType.JWT).build();
        SignedJWT jwt = new SignedJWT(header, claims);
        jwt.sign(new ECDSASigner(vapidSigningKey));
        return "vapid t=" + jwt.serialize() + ", k=" + vapidPublicKeyHeader;
    }

    /** Encrypts {@code plaintext} per RFC 8291 ({@code aes128gcm}) using an ephemeral P-256 sender key. */
    static byte[] encryptPayload(byte[] plaintext, String p256dhBase64Url, String authBase64Url)
            throws GeneralSecurityException {
        byte[] uaPublicBytes = Base64.getUrlDecoder().decode(p256dhBase64Url);
        byte[] authSecret = Base64.getUrlDecoder().decode(authBase64Url);
        if (uaPublicBytes.length != P256_UNCOMPRESSED_LENGTH || uaPublicBytes[0] != 0x04) {
            throw new IllegalArgumentException("Invalid subscriber p256dh key");
        }
        if (authSecret.length != AUTH_SECRET_LENGTH) {
            throw new IllegalArgumentException("Invalid subscriber auth secret");
        }

        ECPublicKey uaPublicKey = decodeUncompressedP256(uaPublicBytes);
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("EC");
        kpg.initialize(new ECGenParameterSpec("secp256r1"), RANDOM);
        KeyPair asKeyPair = kpg.generateKeyPair();
        byte[] asPublicBytes = encodeUncompressedP256((ECPublicKey) asKeyPair.getPublic());

        KeyAgreement ka = KeyAgreement.getInstance("ECDH");
        ka.init(asKeyPair.getPrivate());
        ka.doPhase(uaPublicKey, true);
        byte[] ecdhSecret = ka.generateSecret();

        byte[] salt = new byte[SALT_LENGTH];
        RANDOM.nextBytes(salt);

        byte[] prkKey = hmacSha256(authSecret, ecdhSecret);
        byte[] keyInfo = new byte[INFO_KEY_PREFIX.length + uaPublicBytes.length + asPublicBytes.length + 1];
        int offset = 0;
        System.arraycopy(INFO_KEY_PREFIX, 0, keyInfo, offset, INFO_KEY_PREFIX.length);
        offset += INFO_KEY_PREFIX.length;
        System.arraycopy(uaPublicBytes, 0, keyInfo, offset, uaPublicBytes.length);
        offset += uaPublicBytes.length;
        System.arraycopy(asPublicBytes, 0, keyInfo, offset, asPublicBytes.length);
        keyInfo[keyInfo.length - 1] = 0x01;
        byte[] ikm = hmacSha256(prkKey, keyInfo);

        byte[] prk = hmacSha256(salt, ikm);
        byte[] cek = Arrays.copyOf(hmacSha256(prk, INFO_CEK), 16);
        byte[] nonce = Arrays.copyOf(hmacSha256(prk, INFO_NONCE), 12);

        byte[] paddedPlaintext = new byte[plaintext.length + 1];
        System.arraycopy(plaintext, 0, paddedPlaintext, 0, plaintext.length);
        paddedPlaintext[plaintext.length] = 0x02;

        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(cek, "AES"), new GCMParameterSpec(128, nonce));
        byte[] ciphertext = cipher.doFinal(paddedPlaintext);

        ByteBuffer out = ByteBuffer.allocate(SALT_LENGTH + 4 + 1 + asPublicBytes.length + ciphertext.length);
        out.put(salt);
        out.putInt(RECORD_SIZE);
        out.put((byte) asPublicBytes.length);
        out.put(asPublicBytes);
        out.put(ciphertext);
        return out.array();
    }

    private static byte[] hmacSha256(byte[] key, byte[] data) throws GeneralSecurityException {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key, "HmacSHA256"));
        return mac.doFinal(data);
    }

    private static ECPublicKey decodeUncompressedP256(byte[] bytes) throws GeneralSecurityException {
        BigInteger x = new BigInteger(1, Arrays.copyOfRange(bytes, 1, 1 + P256_COORD_LENGTH));
        BigInteger y = new BigInteger(1, Arrays.copyOfRange(bytes, 1 + P256_COORD_LENGTH, P256_UNCOMPRESSED_LENGTH));
        KeyFactory kf = KeyFactory.getInstance("EC");
        return (ECPublicKey) kf.generatePublic(new ECPublicKeySpec(new ECPoint(x, y), P256_SPEC));
    }

    private static byte[] encodeUncompressedP256(ECPublicKey key) {
        ECPoint point = key.getW();
        byte[] out = new byte[P256_UNCOMPRESSED_LENGTH];
        out[0] = 0x04;
        copyCoordinate(point.getAffineX(), out, 1);
        copyCoordinate(point.getAffineY(), out, 1 + P256_COORD_LENGTH);
        return out;
    }

    private static void copyCoordinate(BigInteger coord, byte[] dest, int offset) {
        byte[] raw = coord.toByteArray();
        int srcPos = raw.length > P256_COORD_LENGTH ? raw.length - P256_COORD_LENGTH : 0;
        int len = Math.min(raw.length, P256_COORD_LENGTH);
        System.arraycopy(raw, srcPos, dest, offset + (P256_COORD_LENGTH - len), len);
    }

    private static ECParameterSpec createP256Spec() {
        try {
            AlgorithmParameters params = AlgorithmParameters.getInstance("EC");
            params.init(new ECGenParameterSpec("secp256r1"));
            return params.getParameterSpec(ECParameterSpec.class);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("P-256 curve unavailable", e);
        }
    }

    @Nullable
    private static ECKey parseVapidKey(@Nullable String publicKeyB64, @Nullable String privateKeyB64) {
        if (publicKeyB64 == null || publicKeyB64.isBlank() || privateKeyB64 == null || privateKeyB64.isBlank()) {
            return null;
        }
        try {
            byte[] pub = Base64.getUrlDecoder().decode(publicKeyB64.trim());
            byte[] priv = Base64.getUrlDecoder().decode(privateKeyB64.trim());
            if (pub.length != P256_UNCOMPRESSED_LENGTH || pub[0] != 0x04 || priv.length != P256_COORD_LENGTH) {
                log.warn("Ignoring malformed VAPID key configuration");
                return null;
            }
            Base64URL x = Base64URL.encode(Arrays.copyOfRange(pub, 1, 1 + P256_COORD_LENGTH));
            Base64URL y = Base64URL.encode(Arrays.copyOfRange(pub, 1 + P256_COORD_LENGTH, P256_UNCOMPRESSED_LENGTH));
            Base64URL d = Base64URL.encode(priv);
            return new ECKey.Builder(Curve.P_256, x, y).d(d).build();
        } catch (IllegalArgumentException e) {
            log.warn("Ignoring invalid base64url VAPID key configuration: {}", e.getMessage());
            return null;
        }
    }

    private static PushHttpTransport defaultTransport() {
        HttpClient client = HttpClient.newBuilder()
                .connectTimeout(CONNECT_TIMEOUT)
                .build();
        return (endpoint, body, vapidAuth) -> {
            HttpRequest request = HttpRequest.newBuilder(endpoint)
                    .timeout(REQUEST_TIMEOUT)
                    .header("Authorization", vapidAuth)
                    .header("TTL", "86400")
                    .header("Urgency", "high")
                    .header("Content-Encoding", "aes128gcm")
                    .header("Content-Type", "application/octet-stream")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(body))
                    .build();
            HttpResponse<Void> response = client.send(request, HttpResponse.BodyHandlers.discarding());
            return response.statusCode();
        };
    }
}
