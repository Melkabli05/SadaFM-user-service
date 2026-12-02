package com.sadafm.userservice.service.impl;

import com.sadafm.userservice.config.NotificationProperties;
import com.sadafm.userservice.domain.entity.PushSubscription;
import com.sadafm.userservice.domain.enums.NotificationType;
import com.sadafm.userservice.dto.response.NotificationResponse;
import com.sadafm.userservice.repository.PushSubscriptionRepository;
import io.micronaut.serde.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.math.BigInteger;
import java.net.URI;
import java.nio.ByteBuffer;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.ECPrivateKey;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VapidWebPushServiceTest {

    @Test
    void encryptsRfc8291PayloadCapsConcurrencyAt16AndRemoves410Subscriptions() throws Exception {
        KeyPair vapidPair = generateP256();
        String vapidPublicB64 = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(encodeUncompressed((ECPublicKey) vapidPair.getPublic()));
        String vapidPrivateB64 = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(encodeScalar((ECPrivateKey) vapidPair.getPrivate()));

        KeyPair uaPair = generateP256();
        String p256dh = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(encodeUncompressed((ECPublicKey) uaPair.getPublic()));
        byte[] auth = new byte[16];
        Arrays.fill(auth, (byte) 7);
        String authSecret = Base64.getUrlEncoder().withoutPadding().encodeToString(auth);

        List<PushSubscription> stored = new ArrayList<>();
        Map<UUID, NotificationResponse> batch = new LinkedHashMap<>();
        UUID roomId = UUID.randomUUID();
        for (int i = 0; i < 40; i++) {
            UUID uid = UUID.randomUUID();
            stored.add(new PushSubscription(
                    UUID.randomUUID(),
                    uid,
                    "https://push.example.test/sub/" + i,
                    p256dh,
                    authSecret,
                    "web",
                    Instant.now()));
            batch.put(uid, new NotificationResponse(
                    UUID.randomUUID(),
                    UUID.randomUUID(),
                    "Alice",
                    null,
                    NotificationType.HOST_WENT_LIVE,
                    roomId,
                    "Alice is live",
                    "Join now",
                    false,
                    Instant.now()));
        }

        List<String> deletedEndpoints = new CopyOnWriteArrayList<>();
        PushSubscriptionRepository repo = (PushSubscriptionRepository) Proxy.newProxyInstance(
                PushSubscriptionRepository.class.getClassLoader(),
                new Class<?>[]{PushSubscriptionRepository.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "findByUserIdIn" -> stored;
                    case "deleteByEndpointIn" -> {
                        Collection<?> endpoints = (Collection<?>) args[0];
                        endpoints.forEach(ep -> deletedEndpoints.add(String.valueOf(ep)));
                        yield endpoints.size();
                    }
                    case "findById" -> Optional.empty();
                    default -> 0;
                });

        NotificationProperties props = new NotificationProperties(
                "sec", null, vapidPublicB64, vapidPrivateB64, "mailto:test@sadafm.app",
                16, Duration.ofMinutes(30), Duration.ofMinutes(5), Duration.ofHours(24),
                Duration.ofHours(1), Duration.ofSeconds(25), 14, 30);

        AtomicInteger inFlight = new AtomicInteger();
        AtomicInteger maxConcurrent = new AtomicInteger();
        AtomicInteger delivered = new AtomicInteger();

        VapidWebPushServiceImpl.PushHttpTransport fakeTransport = (URI endpoint, byte[] body, String authHeader) -> {
            int current = inFlight.incrementAndGet();
            maxConcurrent.accumulateAndGet(current, Math::max);
            try {
                // Verify aes128gcm header (salt 16 + rs 4 + idlen 1 + keyid 65 = 86 + ciphertext)
                assertTrue(body.length > 86);
                ByteBuffer buf = ByteBuffer.wrap(body);
                buf.position(16);
                assertEquals(4096, buf.getInt());
                assertEquals(65, Byte.toUnsignedInt(buf.get()));
                assertTrue(authHeader.startsWith("vapid t=") && authHeader.contains(", k=" + vapidPublicB64));
                Thread.sleep(15);
                delivered.incrementAndGet();
                return endpoint.getPath().endsWith("/0") || endpoint.getPath().endsWith("/1") ? 410 : 201;
            } finally {
                inFlight.decrementAndGet();
            }
        };

        try (ExecutorService virtualPool = Executors.newVirtualThreadPerTaskExecutor()) {
            VapidWebPushServiceImpl service = new VapidWebPushServiceImpl(
                    repo, props, ObjectMapper.getDefault(), virtualPool, fakeTransport);
            service.sendBatch(batch);

            long deadline = System.currentTimeMillis() + 5000;
            while ((delivered.get() < 40 || deletedEndpoints.size() < 2) && System.currentTimeMillis() < deadline) {
                Thread.sleep(20);
            }

            assertEquals(40, delivered.get());
            assertTrue(maxConcurrent.get() <= 16, "Expected max concurrent <= 16, got " + maxConcurrent.get());
            assertTrue(maxConcurrent.get() >= 2, "Expected concurrent execution on virtual threads");
            assertEquals(2, deletedEndpoints.size());
            assertTrue(deletedEndpoints.contains("https://push.example.test/sub/0"));
            assertTrue(deletedEndpoints.contains("https://push.example.test/sub/1"));
        }
    }

    private static KeyPair generateP256() throws Exception {
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("EC");
        kpg.initialize(new ECGenParameterSpec("secp256r1"));
        return kpg.generateKeyPair();
    }

    private static byte[] encodeUncompressed(ECPublicKey key) {
        byte[] out = new byte[65];
        out[0] = 0x04;
        copyFixed(key.getW().getAffineX(), out, 1, 32);
        copyFixed(key.getW().getAffineY(), out, 33, 32);
        return out;
    }

    private static byte[] encodeScalar(ECPrivateKey key) {
        byte[] out = new byte[32];
        copyFixed(key.getS(), out, 0, 32);
        return out;
    }

    private static void copyFixed(BigInteger value, byte[] dest, int offset, int length) {
        byte[] raw = value.toByteArray();
        int srcPos = raw.length > length ? raw.length - length : 0;
        int copyLen = Math.min(raw.length, length);
        System.arraycopy(raw, srcPos, dest, offset + (length - copyLen), copyLen);
    }
}
