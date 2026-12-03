package com.sadafm.userservice;

import com.sadafm.userservice.preferences.service.NotificationPreferences;
import com.sadafm.userservice.preferences.service.PresencePreferences;
import com.sadafm.userservice.support.ApiTestBase;
import io.micronaut.core.type.Argument;
import io.micronaut.http.HttpHeaders;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.MediaType;
import io.micronaut.http.client.exceptions.HttpClientResponseException;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class PreferencesApiTest extends ApiTestBase {
    private static final String PATH = "/api/v1/users/me/preferences";

    @Inject
    NotificationPreferences preferences;

    @Inject
    PresencePreferences presence;

    @Override
    public Map<String, String> getProperties() {
        var properties = new LinkedHashMap<>(super.getProperties());
        properties.put("notifications.internal-secret", "test-presence-secret");
        return properties;
    }

    @Test
    void enforcesPresenceAndInvitePrivacy() {
        register("alice");
        register("bobby");
        http.retrieve(withDpop(HttpRequest.PATCH(PATH,
                Map.of("privacy", Map.of("allowRoomInvites", "FOLLOWING", "showOnlineStatus", false))), "alice"), MAP);
        assertEquals(List.of(id("bobby")), presence.visibleUsers(List.of(id("alice"), id("bobby"))));
        String visibility = "/api/v1/notifications/internal/presence-visibility";
        List<UUID> candidates = List.of(id("alice"), id("bobby"));
        assertEquals(HttpStatus.UNAUTHORIZED, assertThrows(HttpClientResponseException.class,
                () -> http.exchange(HttpRequest.POST(visibility, candidates))).getStatus());
        assertEquals(List.of(id("bobby")), http.retrieve(HttpRequest.POST(visibility, candidates)
                .header("X-Internal-Service-Secret", "test-presence-secret"), Argument.listOf(UUID.class)));
        assertEquals(List.of(), preferences.filterAllowedRecipients(List.of(id("alice")),
                NotificationPreferences.Kind.ROOM_DIRECT_INVITE, id("bobby")));
        follow("alice", "bobby");
        assertEquals(List.of(id("alice")), preferences.filterAllowedRecipients(List.of(id("alice")),
                NotificationPreferences.Kind.ROOM_DIRECT_INVITE, id("bobby")));
    }

    @Test
    void mutingAFollowedHostOnlySuppressesLiveAlertsAndResetsOnRefollow() {
        register("alice");
        register("bobby");
        String path = userPath("bobby", "/follow/live-notifications");

        assertEquals(HttpStatus.NOT_FOUND, assertThrows(HttpClientResponseException.class,
                () -> send(HttpRequest.PATCH(path, Map.of("muted", true)), "alice")).getStatus());

        follow("alice", "bobby");
        assertEquals(false, get(path, "alice").get("muted"));
        assertEquals(HttpStatus.NO_CONTENT, send(HttpRequest.PATCH(path, Map.of("muted", true)), "alice").getStatus());
        assertEquals(true, get(path, "alice").get("muted"));
        assertEquals(List.of(), preferences.hostLiveRecipients(id("bobby")));
        assertEquals(List.of(), preferences.filterAllowedRecipients(List.of(id("alice")),
                NotificationPreferences.Kind.HOST_WENT_LIVE, id("bobby")));
        assertEquals(List.of(id("alice")), preferences.filterAllowedRecipients(List.of(id("alice")),
                NotificationPreferences.Kind.ROOM_DIRECT_INVITE, id("bobby")));

        unfollow("alice", "bobby");
        follow("alice", "bobby");
        assertEquals(false, get(path, "alice").get("muted"));
        assertEquals(List.of(id("alice")), preferences.hostLiveRecipients(id("bobby")));
    }

    @Test
    void quietHoursCanBeSetAndRemovedWithMergePatch() {
        register("alice");
        LocalTime now = LocalTime.now(ZoneOffset.UTC).withNano(0);
        http.retrieve(withDpop(HttpRequest.PATCH(PATH, Map.of("notifications", Map.of(
                "quietHours", Map.of("start", now.minusHours(1).toString(),
                        "end", now.plusHours(1).toString(), "timezone", "UTC"))))
                .contentType(new MediaType("application/merge-patch+json")), "alice"), MAP);
        assertEquals(List.of(), preferences.filterAllowedRecipients(List.of(id("alice")),
                NotificationPreferences.Kind.HOST_WENT_LIVE, id("bobby")));

        http.retrieve(withDpop(HttpRequest.PATCH(PATH, "{\"notifications\":{\"quietHours\":null}}")
                .contentType(new MediaType("application/merge-patch+json")), "alice"), MAP);
        assertEquals(List.of(id("alice")), preferences.filterAllowedRecipients(List.of(id("alice")),
                NotificationPreferences.Kind.HOST_WENT_LIVE, id("bobby")));
    }

    @Test
    void patchesAndResetsAccountPreferences() {
        register("alice");
        register("bobby");
        var defaults = http.exchange(withDpop(HttpRequest.GET(PATH), "alice"), MAP);
        assertEquals("SYSTEM", defaults.body().get("theme"));
        assertEquals(List.of(), defaults.body().get("roomLanguages"));
        String tag = defaults.header(HttpHeaders.ETAG);
        var unchanged = http.exchange(withDpop(HttpRequest.GET(PATH).header(HttpHeaders.IF_NONE_MATCH, tag), "alice"));
        assertEquals(HttpStatus.NOT_MODIFIED, unchanged.getStatus());

        var themed = http.exchange(withDpop(HttpRequest.PATCH(PATH, Map.of("theme", "DARK")), "alice"), MAP);
        assertNotEquals(tag, themed.header(HttpHeaders.ETAG));
        var patched = http.retrieve(withDpop(HttpRequest.PATCH(PATH,
                Map.of("notifications", Map.of("newFollower", false))), "alice"), MAP);
        assertEquals("DARK", patched.get("theme"));
        assertEquals(Boolean.FALSE, ((Map<?, ?>) patched.get("notifications")).get("newFollower"));
        assertEquals(Boolean.TRUE, ((Map<?, ?>) patched.get("notifications")).get("hostWentLive"));
        assertEquals(List.of(id("bobby")), preferences.filterAllowedRecipients(List.of(id("alice"), id("bobby")),
                NotificationPreferences.Kind.NEW_FOLLOWER, id("carol")));

        follow("alice", "bobby");
        assertEquals(List.of(id("alice")), preferences.hostLiveRecipients(id("bobby")));
        patch(PATH, "alice", Map.of("notifications", Map.of("hostWentLive", false)));
        assertEquals(List.of(), preferences.hostLiveRecipients(id("bobby")));

        assertEquals(defaults.body(), http.retrieve(withDpop(HttpRequest.DELETE(PATH), "alice"), MAP));
    }
}
