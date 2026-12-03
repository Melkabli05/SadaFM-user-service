package com.sadafm.userservice.notification.repository;

import com.sadafm.userservice.notification.domain.Notification;
import com.sadafm.userservice.notification.domain.NotificationType;
import com.sadafm.userservice.notification.domain.PushSubscription;
import io.micronaut.core.annotation.Nullable;
import io.micronaut.data.model.CursoredPage;
import io.micronaut.data.model.CursoredPageable;
import jakarta.inject.Singleton;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;

import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Singleton
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class NotificationStore {
    private final NotificationRepository notifications;
    private final PushSubscriptionRepository subscriptions;
    private final NotificationBulkRepository bulkNotifications;

    public long countByRecipientIdAndReadFalse(UUID recipientId) {
        return notifications.countByRecipientIdAndReadFalse(recipientId);
    }

    public int deleteExpired(Instant readBefore, Instant unreadBefore) {
        return notifications.deleteExpired(readBefore, unreadBefore);
    }

    public Optional<Notification> findByIdAndRecipientId(UUID id, UUID recipientId) {
        return notifications.findByIdAndRecipientId(id, recipientId);
    }

    public CursoredPage<Notification> findByRecipientId(UUID recipientId, CursoredPageable pageable) {
        return notifications.findByRecipientId(recipientId, pageable);
    }

    public List<Notification> findMissedAfter(UUID recipientId, Instant afterCreatedAt, UUID afterId, int limit) {
        return notifications.findMissedAfter(recipientId, afterCreatedAt, afterId, limit);
    }

    public int markAllRead(UUID recipientId) {
        return notifications.markAllRead(recipientId);
    }

    public int markRead(UUID id, UUID recipientId) {
        return notifications.markRead(id, recipientId);
    }

    public int deleteByRecipientId(UUID recipientId) {
        return notifications.deleteByRecipientId(recipientId);
    }

    public int deleteByIdAndRecipientId(UUID id, UUID recipientId) {
        return notifications.deleteByIdAndRecipientId(id, recipientId);
    }

    public int deleteByRecipientIdAndReadFalse(UUID recipientId) {
        return notifications.deleteByRecipientIdAndReadFalse(recipientId);
    }

    public int deleteByRecipientIdAndTypeIn(UUID recipientId, Collection<NotificationType> types) {
        return notifications.deleteByRecipientIdAndTypeIn(recipientId, types);
    }

    public void saveSubscription(UUID id, UUID userId, String endpoint, String p256dhKey, String authSecret,
                @Nullable String platform, Instant createdAt) {
        subscriptions.upsert(id, userId, endpoint, p256dhKey, authSecret, platform, createdAt);
    }

    public int deleteByUserIdAndEndpoint(UUID userId, String endpoint) {
        return subscriptions.deleteByUserIdAndEndpoint(userId, endpoint);
    }

    public int deleteSubscriptions(UUID userId) {
        return subscriptions.deleteByUserId(userId);
    }

    public List<PushSubscription> findSubscriptions(Collection<UUID> userIds) {
        return subscriptions.findByUserIdIn(userIds);
    }

    public int deleteEndpoints(Collection<String> endpoints) {
        return subscriptions.deleteByEndpointIn(endpoints);
    }

    public record BatchInsertResult(Map<UUID, UUID> insertedIds, boolean deduplicated) {}

    public BatchInsertResult insertBatch(
            List<UUID> recipientIds,
            UUID actorId,
            @Nullable String actorName,
            @Nullable String actorAvatar,
            NotificationType type,
            @Nullable UUID referenceId,
            @Nullable String title,
            @Nullable String body,
            Instant createdAt,
            @Nullable Duration dedupTtl) {
        return bulkNotifications.insertBatch(recipientIds, actorId, actorName, actorAvatar, type, referenceId, title, body, createdAt, dedupTtl);
    }

    public void clearDedup(String key) {
        notifications.clearDispatchClaim(key);
    }

    public void deleteExpiredDedup(Instant now) {
        notifications.deleteExpiredDispatchClaims(now);
    }
}
