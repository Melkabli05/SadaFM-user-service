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
import java.util.OptionalLong;
import java.util.UUID;

@Singleton
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class NotificationStore {
    private final NotificationRepository notifications;
    private final PushSubscriptionRepository subscriptions;
    private final NotificationBulkRepository bulkNotifications;
    private final NotificationRedisRepository redis;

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

    public Map<UUID, UUID> insertBatch(
            List<UUID> recipientIds,
            UUID actorId,
            @Nullable String actorName,
            @Nullable String actorAvatar,
            NotificationType type,
            @Nullable UUID referenceId,
            @Nullable String title,
            @Nullable String body,
            Instant createdAt) {
        return bulkNotifications.insertBatch(recipientIds, actorId, actorName, actorAvatar, type, referenceId, title, body, createdAt);
    }

    public void clearDedup(String key) {
        redis.clearDedup(key);
    }

    public void decrementUnreadIfPresent(UUID userId) {
        redis.decrementUnreadIfPresent(userId);
    }

    public OptionalLong getUnreadCount(UUID userId) {
        return redis.getUnreadCount(userId);
    }

    public void incrementExistingUnreadBatch(Collection<UUID> recipientIds) {
        redis.incrementExistingUnreadBatch(recipientIds);
    }

    public void setUnreadCount(UUID userId, long count) {
        redis.setUnreadCount(userId, count);
    }

    public boolean tryClaimDedup(String key, Duration ttl) {
        return redis.tryClaimDedup(key, ttl);
    }
}
