package com.sadafm.userservice.notification.service.impl;

import com.sadafm.userservice.notification.config.NotificationProperties;
import com.sadafm.userservice.notification.domain.NotificationType;
import com.sadafm.userservice.notification.domain.PushSubscription;
import com.sadafm.userservice.notification.dto.DispatchNotificationResponse;
import com.sadafm.userservice.notification.dto.InternalDispatchNotificationRequest;
import com.sadafm.userservice.notification.dto.NotificationResponse;
import com.sadafm.userservice.notification.dto.PushSubscriptionRequest;
import com.sadafm.userservice.notification.repository.TestNotificationStore;
import com.sadafm.userservice.notification.service.NotificationStreamRegistry;
import com.sadafm.userservice.notification.service.WebPushService;
import com.sadafm.userservice.preferences.service.NotificationPreferences;
import com.sadafm.userservice.profile.service.ProfileDirectory;
import com.sadafm.userservice.social.service.SocialRelationships;
import io.micronaut.serde.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.zalando.problem.ThrowableProblem;

import java.lang.reflect.Proxy;
import java.net.URI;
import java.security.KeyPairGenerator;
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
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class NotificationServiceSecurityTest {

    @Test
    void rejectsUnsafePushEndpoints() throws Exception {
        NotificationServiceImpl service = createService(List.of(), null, null, null);
        String p256dh = validP256dh();
        String auth = validAuth();
        for (String unsafeUrl : List.of(
                "http://fcm.googleapis.com/fcm/send/abc",
                "https://localhost/sub",
                "https://push.localhost/sub",
                "https://internal-gw.local/sub",
                "https://metadata.google.internal/computeMetadata/v1/",
                "https://127.0.0.1/sub",
                "https://169.254.169.254/latest/meta-data",
                "https://10.0.0.5/sub",
                "https://172.16.0.1/sub",
                "https://192.168.1.10/sub",
                "https://100.64.0.1/sub",
                "https://0.0.0.0/sub",
                "https://2130706433/sub",
                "https://[::1]/sub",
                "https://[fe80::1]/sub",
                "https://[fd00::1]/sub",
                "https://[::ffff:127.0.0.1]/sub",
                "https://user:pass@fcm.googleapis.com/sub",
                "https://fcm.googleapis.com:8443/sub",
                "https://redis/sub")) {
            PushSubscriptionRequest req = new PushSubscriptionRequest(unsafeUrl, p256dh, auth, "web");
            ThrowableProblem ex = assertThrows(
                    ThrowableProblem.class,
                    () -> service.registerPushSubscription(UUID.randomUUID(), req),
                    () -> "Expected rejection for " + unsafeUrl);
            assertEquals(400, ex.getStatus().getStatusCode());
        }
    }

    @Test
    void acceptsPublicHttpsPushEndpoints() throws Exception {
        AtomicReference<String> persisted = new AtomicReference<>();
        NotificationServiceImpl service = createService(List.of(), null, persisted, null);
        String p256dh = validP256dh();
        String auth = validAuth();
        for (String safeUrl : List.of(
                "https://fcm.googleapis.com/fcm/send/abc",
                "https://updates.push.services.mozilla.com/wpush/v2/abc",
                "https://web.push.apple.com/QWerty",
                "https://fcm.googleapis.com:443/fcm/send/abc",
                "https://push.example.test/sub/0")) {
            PushSubscriptionRequest req = new PushSubscriptionRequest(safeUrl, p256dh, auth, "web");
            service.registerPushSubscription(UUID.randomUUID(), req);
            assertEquals(safeUrl, persisted.get());
        }
    }

    @Test
    void filtersBlockedUsersAndSanitizesUnsafeActorAvatarsOnDispatch() {
        UUID actorId = UUID.randomUUID();
        UUID allowedRecipient = UUID.randomUUID();
        UUID blockedRecipient = UUID.randomUUID();
        AtomicReference<List<UUID>> insertedRecipients = new AtomicReference<>(List.of());
        AtomicReference<String> insertedAvatar = new AtomicReference<>("UNSET");

        NotificationServiceImpl service = createService(
                List.of(blockedRecipient),
                insertedRecipients::set,
                null,
                insertedAvatar);

        DispatchNotificationResponse res = service.dispatchInternal(new InternalDispatchNotificationRequest(
                NotificationType.ROOM_DIRECT_INVITE,
                actorId,
                "Alice",
                "javascript:alert(1)",
                UUID.randomUUID(),
                null,
                "Come join",
                List.of(allowedRecipient, blockedRecipient)));

        assertEquals(1, res.delivered());
        assertEquals(List.of(allowedRecipient), insertedRecipients.get());
        assertNull(insertedAvatar.get());

        service.dispatchInternal(new InternalDispatchNotificationRequest(
                NotificationType.COMMENT_MENTION,
                actorId,
                "Alice",
                "/avatars/avatar-03.svg",
                UUID.randomUUID(),
                null,
                "Hi",
                List.of(allowedRecipient)));
        assertEquals("/avatars/avatar-03.svg", insertedAvatar.get());

        // notifyNewFollower routes through dispatchInternal so block filtering and title formatting share one path.
        service.notifyNewFollower(actorId, blockedRecipient);
        assertEquals(List.of(allowedRecipient), insertedRecipients.get());
        service.notifyNewFollower(actorId, allowedRecipient);
        assertEquals(List.of(allowedRecipient), insertedRecipients.get());
    }

    @Test
    void webPushSkipsStoredUnsafeEndpointBeforeHttpTransport() throws Exception {
        UUID recipientId = UUID.randomUUID();
        PushSubscription unsafe = new PushSubscription(
                UUID.randomUUID(),
                recipientId,
                "https://169.254.169.254/latest/meta-data",
                validP256dh(),
                validAuth(),
                "web",
                Instant.now());

        TestNotificationStore repo = new TestNotificationStore() {
            @Override
            public List<PushSubscription> findSubscriptions(Collection<UUID> userIds) {
                return List.of(unsafe);
            }
        };

        AtomicInteger transportCalls = new AtomicInteger();
        VapidWebPushServiceImpl.PushHttpTransport transport = (URI endpoint, byte[] body, String auth) -> {
            transportCalls.incrementAndGet();
            return 201;
        };

        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            VapidWebPushServiceImpl push = new VapidWebPushServiceImpl(
                    repo, defaultProps(), ObjectMapper.getDefault(), pool, transport);
            push.sendBatch(Map.of(recipientId, new NotificationResponse(
                    UUID.randomUUID(),
                    UUID.randomUUID(),
                    "Alice",
                    null,
                    NotificationType.ROOM_DIRECT_INVITE,
                    UUID.randomUUID(),
                    "Invite",
                    "Join",
                    false,
                    Instant.now())));
            Thread.sleep(100);
            assertEquals(0, transportCalls.get());
        }
    }

    private static NotificationServiceImpl createService(
            List<UUID> blockedIds,
            java.util.function.Consumer<List<UUID>> onInsertRecipients,
            AtomicReference<String> persistedEndpoint,
            AtomicReference<String> insertedAvatar) {
        SocialRelationships relationships = (SocialRelationships) Proxy.newProxyInstance(
                SocialRelationships.class.getClassLoader(), new Class<?>[]{SocialRelationships.class},
                (p, m, a) -> "findBlockedBetween".equals(m.getName()) ? blockedIds : List.of());
        ProfileDirectory userSvc = (ProfileDirectory) Proxy.newProxyInstance(
                ProfileDirectory.class.getClassLoader(),
                new Class<?>[]{ProfileDirectory.class},
                (p, m, a) -> List.of());
        NotificationStreamRegistry registry = (NotificationStreamRegistry) Proxy.newProxyInstance(
                NotificationStreamRegistry.class.getClassLoader(),
                new Class<?>[]{NotificationStreamRegistry.class},
                (p, m, a) -> "isOnline".equals(m.getName()) ? false : null);
        WebPushService webPush = (WebPushService) Proxy.newProxyInstance(
                WebPushService.class.getClassLoader(),
                new Class<?>[]{WebPushService.class},
                (p, m, a) -> null);

        TestNotificationStore store = new TestNotificationStore() {
            @Override
            public void saveSubscription(UUID id, UUID userId, String endpoint, String p256dhKey, String authSecret,
                                         String platform, Instant createdAt) {
                if (persistedEndpoint != null) {
                    persistedEndpoint.set(endpoint);
                }
            }

            @Override
            public BatchInsertResult insertBatch(
                    List<UUID> recipientIds,
                    UUID actorId,
                    String actorName,
                    String actorAvatar,
                    NotificationType type,
                    UUID referenceId,
                    String title,
                    String body,
                    Instant createdAt, Duration dedupTtl) {
                if (onInsertRecipients != null) {
                    onInsertRecipients.accept(new ArrayList<>(recipientIds));
                }
                if (insertedAvatar != null) {
                    insertedAvatar.set(actorAvatar);
                }
                Map<UUID, UUID> out = new LinkedHashMap<>();
                for (UUID r : recipientIds) {
                    out.put(r, UUID.randomUUID());
                }
                return new BatchInsertResult(out, false);
            }

        };

        NotificationPreferences preferences = new NotificationPreferences() {
            @Override
            public List<UUID> hostLiveRecipients(UUID actorId) {
                return List.of();
            }

            @Override
            public List<UUID> filterAllowedRecipients(List<UUID> recipients, Kind kind, UUID actorId) {
                return recipients;
            }
        };
        return new NotificationServiceImpl(store, relationships, userSvc, registry, webPush, defaultProps(), preferences);
    }

    private static NotificationProperties defaultProps() {
        return new NotificationProperties(
                "sec", null, null, null, "mailto:test@sadafm.app",
                16, Duration.ofMinutes(30), Duration.ofMinutes(5), Duration.ofHours(24),
                Duration.ofSeconds(25), 14, 30);
    }

    private static String validP256dh() throws Exception {
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("EC");
        kpg.initialize(new ECGenParameterSpec("secp256r1"));
        ECPublicKey pub = (ECPublicKey) kpg.generateKeyPair().getPublic();
        byte[] out = new byte[65];
        out[0] = 0x04;
        byte[] x = pub.getW().getAffineX().toByteArray();
        byte[] y = pub.getW().getAffineY().toByteArray();
        System.arraycopy(x, Math.max(0, x.length - 32), out, 1 + Math.max(0, 32 - x.length), Math.min(32, x.length));
        System.arraycopy(y, Math.max(0, y.length - 32), out, 33 + Math.max(0, 32 - y.length), Math.min(32, y.length));
        return Base64.getUrlEncoder().withoutPadding().encodeToString(out);
    }

    private static String validAuth() {
        byte[] auth = new byte[16];
        Arrays.fill(auth, (byte) 5);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(auth);
    }
}
