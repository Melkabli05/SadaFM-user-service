package com.sadafm.userservice.notification.repository;

import com.nimbusds.jose.jwk.ECKey;
import com.sadafm.userservice.notification.domain.NotificationType;
import com.sadafm.userservice.notification.service.NotificationService;
import com.sadafm.userservice.notification.service.NotificationStreamRegistry;
import com.sadafm.userservice.support.ApiTestBase;
import com.sadafm.userservice.support.FakeAuth0;
import io.micronaut.http.HttpHeaders;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.client.exceptions.HttpClientResponseException;
import jakarta.inject.Inject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpResponse;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NotificationsApiTest extends ApiTestBase {

    private static final String INTERNAL_SECRET = "test-internal-secret-current";
    private static final String PREVIOUS_SECRET = "test-internal-secret-previous";

    @Inject
    NotificationRepository notificationRepository;

    @Inject
    PushSubscriptionRepository pushSubscriptionRepository;

    @Inject
    NotificationService notificationService;

    @Inject
    NotificationStreamRegistry streamRegistry;

    @Override
    public Map<String, String> getProperties() {
        Map<String, String> props = new HashMap<>(super.getProperties());
        props.put("notifications.internal-secret", INTERNAL_SECRET);
        props.put("notifications.previous-internal-secret", PREVIOUS_SECRET);
        props.put("notifications.sse-heartbeat-interval", "PT2S");
        return props;
    }

    @BeforeEach
    void clearNotifications() {
        notificationRepository.deleteAll();
        pushSubscriptionRepository.deleteAll();
    }

    @Test
    void allowsBrowserPreflightForNotificationStream() {
        var response = http.exchange(HttpRequest.OPTIONS("/api/v1/notifications/stream")
                .header("Origin", "https://jtalk-mocha.vercel.app")
                .header("Access-Control-Request-Method", "GET")
                .header("Access-Control-Request-Headers", "authorization,last-event-id"));
        assertTrue(response.getStatus().getCode() < 300);
        assertEquals("https://jtalk-mocha.vercel.app", response.header("Access-Control-Allow-Origin"));
    }

    @Test
    void followPublishesNewFollowerNotificationClearsDedupOnUnfollowAndUpdatesUnreadCount() {
        register("alice");
        register("bob");

        follow("alice", "bob");

        await("new follower notification", 3000, () -> unreadCount("bob") == 1);

        Map<String, Object> inbox = get("/api/v1/notifications", "bob");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> content = (List<Map<String, Object>>) inbox.get("content");
        assertEquals(1, content.size());
        Map<String, Object> first = content.getFirst();
        assertEquals("NEW_FOLLOWER", first.get("type"));
        assertEquals(id("alice").toString(), first.get("actorId"));
        assertEquals(false, first.get("read"));

        // Mark individual notification read idempotently
        String notificationId = (String) first.get("id");
        send(HttpRequest.PATCH("/api/v1/notifications/" + notificationId + "/read", ""), "bob");
        assertEquals(0, unreadCount("bob"));
        send(HttpRequest.PATCH("/api/v1/notifications/" + notificationId + "/read", ""), "bob");
        assertEquals(0, unreadCount("bob"));

        // Unfollow clears dedup so re-following emits a new notification, while duplicate dispatches for the same follow remain deduplicated
        unfollow("alice", "bob");
        follow("alice", "bob");
        await("re-follow notification", 3000, () -> unreadCount("bob") == 1);
        notificationService.notifyNewFollower(id("alice"), id("bob"));
        assertEquals(2, notificationRepository.findAll().size());
    }

    @Test
    void internalDispatchRequiresValidSecretSupportsDualSecretRotationAndBulkFanOut() {
        register("host");
        List<UUID> followerIds = IntStream.range(0, 50)
                .mapToObj(i -> UUID.randomUUID())
                .toList();

        // Missing or wrong secret -> 401
        Map<String, Object> payload = Map.of(
                "type", NotificationType.HOST_WENT_LIVE.name(),
                "actorId", id("host").toString(),
                "actorName", "host",
                "referenceId", UUID.randomUUID().toString(),
                "title", "host is live",
                "body", "Practise English",
                "recipientIds", followerIds.stream().map(UUID::toString).toList());

        assertEquals(HttpStatus.UNAUTHORIZED, assertThrows(HttpClientResponseException.class,
                () -> http.exchange(HttpRequest.POST("/api/v1/notifications/internal/dispatch", payload))).getStatus());
        assertEquals(HttpStatus.UNAUTHORIZED, assertThrows(HttpClientResponseException.class,
                () -> http.exchange(HttpRequest.POST("/api/v1/notifications/internal/dispatch", payload)
                        .header("X-Internal-Service-Secret", "wrong-secret"))).getStatus());

        // Primary secret succeeds and inserts all 50 in one bulk batch
        Map<String, Object> result = http.retrieve(
                HttpRequest.POST("/api/v1/notifications/internal/dispatch", payload)
                        .header("X-Internal-Service-Secret", INTERNAL_SECRET),
                MAP);
        assertEquals(50, ((Number) result.get("delivered")).intValue());
        assertEquals(false, result.get("deduplicated"));
        assertEquals(1L, notificationService.unreadCount(followerIds.getFirst()));

        // Duplicate HOST_WENT_LIVE for the same roomId within 30 min is deduplicated
        Map<String, Object> deduped = http.retrieve(
                HttpRequest.POST("/api/v1/notifications/internal/dispatch", payload)
                        .header("X-Internal-Service-Secret", PREVIOUS_SECRET),
                MAP);
        assertEquals(0, ((Number) deduped.get("delivered")).intValue());
        assertEquals(true, deduped.get("deduplicated"));

        // Opening a second room by the same host notifies followers immediately
        Map<String, Object> secondRoomPayload = Map.of(
                "type", NotificationType.HOST_WENT_LIVE.name(),
                "actorId", id("host").toString(),
                "actorName", "host",
                "referenceId", UUID.randomUUID().toString(),
                "title", "host is live again",
                "body", "Practise Arabic",
                "recipientIds", followerIds.stream().map(UUID::toString).toList());
        Map<String, Object> secondRoomResult = http.retrieve(
                HttpRequest.POST("/api/v1/notifications/internal/dispatch", secondRoomPayload)
                        .header("X-Internal-Service-Secret", INTERNAL_SECRET),
                MAP);
        assertEquals(50, ((Number) secondRoomResult.get("delivered")).intValue());
        assertEquals(false, secondRoomResult.get("deduplicated"));
    }

    @Test
    void markAllReadAndCursorPaginationWork() {
        register("alice");
        register("bob");
        UUID roomId = UUID.randomUUID();
        for (int i = 0; i < 5; i++) {
            http.exchange(HttpRequest.POST("/api/v1/notifications/internal/dispatch", Map.of(
                    "type", NotificationType.COMMENT_MENTION.name(),
                    "actorId", id("alice").toString(),
                    "actorName", "alice",
                    "referenceId", roomId.toString(),
                    "title", "Mention " + i,
                    "body", "Hey @bob #" + i,
                    "recipientIds", List.of(id("bob").toString())))
                    .header("X-Internal-Service-Secret", INTERNAL_SECRET));
        }

        assertEquals(5, unreadCount("bob"));
        Map<String, Object> page1 = get("/api/v1/notifications?size=2", "bob");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> p1Content = (List<Map<String, Object>>) page1.get("content");
        assertEquals(2, p1Content.size());

        Map<String, Object> lastP1 = p1Content.getLast();
        Map<String, Object> page2 = get(
                "/api/v1/notifications?size=2&afterCreatedAt=" + lastP1.get("createdAt") + "&afterId=" + lastP1.get("id"),
                "bob");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> p2Content = (List<Map<String, Object>>) page2.get("content");
        assertEquals(2, p2Content.size());
        assertFalse(p2Content.stream().anyMatch(item -> item.get("id").equals(lastP1.get("id"))));

        send(HttpRequest.POST("/api/v1/notifications/mark-all-read", ""), "bob");
        assertEquals(0, unreadCount("bob"));
    }

    @Test
    void pushSubscriptionUpsertAndDeleteAreIdempotent() {
        register("alice");
        String endpoint = "https://fcm.googleapis.com/fcm/send/test-sub-1";
        send(HttpRequest.POST("/api/v1/notifications/push-subscriptions", Map.of(
                "endpoint", endpoint,
                "p256dh", "BOr6kG9V9N2_example_p256dh_key",
                "auth", "example_auth_secret",
                "platform", "web")), "alice");
        assertEquals(1, pushSubscriptionRepository.findByUserIdIn(List.of(id("alice"))).size());

        // Upsert with updated keys overwrites existing endpoint row
        send(HttpRequest.POST("/api/v1/notifications/push-subscriptions", Map.of(
                "endpoint", endpoint,
                "p256dh", "BOr6kG9V9N2_updated_p256dh_key",
                "auth", "updated_auth_secret",
                "platform", "ios-pwa")), "alice");
        var subs = pushSubscriptionRepository.findByUserIdIn(List.of(id("alice")));
        assertEquals(1, subs.size());
        assertEquals("ios-pwa", subs.getFirst().platform());

        send(HttpRequest.DELETE("/api/v1/notifications/push-subscriptions", Map.of("endpoint", endpoint)), "alice");
        assertTrue(pushSubscriptionRepository.findByUserIdIn(List.of(id("alice"))).isEmpty());
    }

    @Test
    void sseStreamDeliversLiveEventsAndReplaysMissedNotificationsViaLastEventId() throws Exception {
        register("alice");
        register("bob");
        UUID roomId = UUID.randomUUID();

        // Dispatch one notification before connecting, then another after connecting, to test replay
        http.exchange(HttpRequest.POST("/api/v1/notifications/internal/dispatch", Map.of(
                "type", NotificationType.COMMENT_MENTION.name(),
                "actorId", id("alice").toString(),
                "actorName", "alice",
                "referenceId", roomId.toString(),
                "title", "First",
                "body", "Before reconnect",
                "recipientIds", List.of(id("bob").toString())))
                .header("X-Internal-Service-Secret", INTERNAL_SECRET));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> existing = (List<Map<String, Object>>) get("/api/v1/notifications", "bob").get("content");
        String firstId = (String) existing.getFirst().get("id");

        // Dispatch a second notification while bob is disconnected
        http.exchange(HttpRequest.POST("/api/v1/notifications/internal/dispatch", Map.of(
                "type", NotificationType.ROOM_DIRECT_INVITE.name(),
                "actorId", id("alice").toString(),
                "actorName", "alice",
                "referenceId", roomId.toString(),
                "title", "Second",
                "body", "Missed while offline",
                "recipientIds", List.of(id("bob").toString())))
                .header("X-Internal-Service-Secret", INTERNAL_SECRET));

        ECKey key = FakeAuth0.newDpopKey();
        String accessToken = FakeAuth0.tokenFor(id("bob"), key);
        String streamUrl = baseUrl() + "/api/v1/notifications/stream";
        String proof = FakeAuth0.dpopProofFor("GET", streamUrl, accessToken, key);

        HttpClient client = HttpClient.newHttpClient();
        var req = java.net.http.HttpRequest.newBuilder(URI.create(streamUrl))
                .header(HttpHeaders.AUTHORIZATION, "DPoP " + accessToken)
                .header("DPoP", proof)
                .header("Last-Event-ID", firstId)
                .GET()
                .build();

        CompletableFuture<HttpResponse<java.io.InputStream>> responseFuture =
                client.sendAsync(req, HttpResponse.BodyHandlers.ofInputStream());
        HttpResponse<java.io.InputStream> response = responseFuture.get();
        assertEquals(200, response.statusCode());

        try (var reader = new java.io.BufferedReader(new java.io.InputStreamReader(response.body()))) {
            StringBuilder collected = new StringBuilder();
            long deadline = System.currentTimeMillis() + 5000;
            boolean sawMissed = false;
            boolean sawLive = false;
            boolean dispatchedLive = false;
            while (System.currentTimeMillis() < deadline && (!sawMissed || !sawLive)) {
                if (reader.ready()) {
                    String line = reader.readLine();
                    if (line == null) break;
                    collected.append(line).append('\n');
                    String text = collected.toString();
                    if (text.contains("Missed while offline")) {
                        sawMissed = true;
                        if (!dispatchedLive) {
                            dispatchedLive = true;
                            assertTrue(streamRegistry.isOnline(id("bob")));
                            http.exchange(HttpRequest.POST("/api/v1/notifications/internal/dispatch", Map.of(
                                    "type", NotificationType.COMMENT_MENTION.name(),
                                    "actorId", id("alice").toString(),
                                    "actorName", "alice",
                                    "referenceId", roomId.toString(),
                                    "title", "Third",
                                    "body", "Live frame",
                                    "recipientIds", List.of(id("bob").toString())))
                                    .header("X-Internal-Service-Secret", INTERNAL_SECRET));
                        }
                    }
                    if (text.contains("Live frame")) {
                        sawLive = true;
                    }
                } else {
                    Thread.sleep(25);
                }
            }
            assertEquals("connected", collected.toString().lines().findFirst().orElseThrow().substring(1).strip());
            assertTrue(sawMissed, "Expected Last-Event-ID replay in stream: " + collected);
            assertTrue(sawLive, "Expected live SSE frame in stream: " + collected);
            assertFalse(collected.toString().contains("Before reconnect"), "Should not re-send the anchor event itself");
        }
    }

    private long unreadCount(String userName) {
        return ((Number) get("/api/v1/notifications/unread-count", userName).get("count")).longValue();
    }
}
