package com.sadafm.userservice.notification.repository;

import com.sadafm.userservice.notification.domain.NotificationType;
import com.sadafm.userservice.notification.service.NotificationService;
import com.sadafm.userservice.support.ApiTestBase;
import io.micronaut.data.exceptions.DataAccessException;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NotificationPersistenceTest extends ApiTestBase {
    @Inject
    NotificationBulkRepository bulk;

    @Inject
    NotificationService service;

    @Test
    void retriesAfterInsertRollbackAndDeduplicatesAfterCommit() {
        var recipients = List.of(UUID.randomUUID(), UUID.randomUUID());
        UUID room = UUID.randomUUID();
        assertThrows(DataAccessException.class, () -> insert(recipients, room, "x".repeat(121)));
        assertEquals(2, insert(recipients, room, "Host is live").size());
        assertTrue(insert(recipients, room, "Host is live").isEmpty());
    }

    @Test
    void unreadCountTracksDatabaseChangesWithoutRedis() {
        var recipient = UUID.randomUUID();
        var first = insert(List.of(recipient), UUID.randomUUID(), "First").get(recipient);
        insert(List.of(recipient), UUID.randomUUID(), "Second");
        assertEquals(2, service.unreadCount(recipient));

        service.markRead(recipient, first);
        assertEquals(1, service.unreadCount(recipient));
        service.clearNotifications(recipient, "unread");
        assertEquals(0, service.unreadCount(recipient));

        insert(List.of(recipient), UUID.randomUUID(), "Third");
        service.markAllRead(recipient);
        assertEquals(0, service.unreadCount(recipient));
    }

    private Map<UUID, UUID> insert(List<UUID> recipients, UUID room, String title) {
        return bulk.insertBatch(recipients, id("host"), "Host", null, NotificationType.HOST_WENT_LIVE,
                room, title, null, Instant.now(), Duration.ofMinutes(30));
    }
}
