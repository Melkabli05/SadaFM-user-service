package com.sadafm.userservice.service.impl;

import com.sadafm.userservice.config.NotificationProperties;
import com.sadafm.userservice.config.ProblemType;
import com.sadafm.userservice.domain.entity.Notification;
import com.sadafm.userservice.domain.enums.NotificationType;
import com.sadafm.userservice.dto.request.InternalDispatchNotificationRequest;
import com.sadafm.userservice.dto.request.PushSubscriptionRequest;
import com.sadafm.userservice.dto.response.DispatchNotificationResponse;
import com.sadafm.userservice.dto.response.NotificationResponse;
import com.sadafm.userservice.dto.response.UserSummaryResponse;
import com.sadafm.userservice.repository.FollowRepository;
import com.sadafm.userservice.repository.NotificationBulkRepository;
import com.sadafm.userservice.repository.NotificationRedisRepository;
import com.sadafm.userservice.repository.NotificationRepository;
import com.sadafm.userservice.repository.PushSubscriptionRepository;
import com.sadafm.userservice.service.NotificationService;
import com.sadafm.userservice.service.UserService;
import com.sadafm.userservice.service.WebPushService;
import com.sadafm.userservice.service.stream.NotificationStreamRegistry;
import io.micronaut.core.annotation.Nullable;
import io.micronaut.data.model.CursoredPage;
import io.micronaut.data.model.CursoredPageable;
import io.micronaut.data.model.Pageable;
import io.micronaut.data.model.Sort;
import jakarta.inject.Singleton;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.UUID;

@Singleton
@Slf4j
@RequiredArgsConstructor
class NotificationServiceImpl implements NotificationService {

    private static final Sort NEWEST_FIRST = Sort.of(Sort.Order.desc("createdAt"), Sort.Order.desc("id"));
    private static final int REPLAY_LIMIT = 100;

    private final NotificationRepository notifications;
    private final NotificationBulkRepository bulkNotifications;
    private final PushSubscriptionRepository pushSubscriptions;
    private final NotificationRedisRepository redis;
    private final FollowRepository follows;
    private final UserService userService;
    private final NotificationStreamRegistry streamRegistry;
    private final WebPushService webPush;
    private final NotificationProperties properties;

    @Override
    public CursoredPage<NotificationResponse> listInbox(
            UUID recipientId, int size, @Nullable Instant afterCreatedAt, @Nullable UUID afterId) {
        int clampedSize = Math.min(Math.max(size, 1), 50);
        CursoredPageable pageable = afterCreatedAt != null && afterId != null
                ? CursoredPageable.from(
                        0,
                        Pageable.Cursor.of(afterCreatedAt, afterId),
                        Pageable.Mode.CURSOR_NEXT,
                        clampedSize,
                        NEWEST_FIRST,
                        false)
                : CursoredPageable.from(clampedSize, NEWEST_FIRST);
        return notifications.findByRecipientId(recipientId, pageable).map(NotificationResponse::from);
    }

    @Override
    public long unreadCount(UUID recipientId) {
        try {
            OptionalLong cached = redis.getUnreadCount(recipientId);
            if (cached.isPresent()) {
                return cached.getAsLong();
            }
        } catch (RuntimeException e) {
            log.warn("Could not read cached unread count for {}; falling back to Postgres", recipientId, e);
        }
        long count = notifications.countByRecipientIdAndReadFalse(recipientId);
        try {
            redis.setUnreadCount(recipientId, count);
        } catch (RuntimeException e) {
            log.warn("Could not populate unread count cache for {}", recipientId, e);
        }
        return count;
    }

    @Override
    public void markRead(UUID recipientId, UUID notificationId) {
        int updated = notifications.markRead(notificationId, recipientId);
        if (updated > 0) {
            try {
                redis.decrementUnreadIfPresent(recipientId);
            } catch (RuntimeException e) {
                log.warn("Could not decrement cached unread count for {}", recipientId, e);
            }
        }
    }

    @Override
    public void markAllRead(UUID recipientId) {
        notifications.markAllRead(recipientId);
        try {
            redis.setUnreadCount(recipientId, 0L);
        } catch (RuntimeException e) {
            log.warn("Could not reset cached unread count for {}", recipientId, e);
        }
    }

    @Override
    public List<NotificationResponse> replayMissed(UUID recipientId, String lastEventId) {
        ReplayAnchor anchor = parseAnchor(recipientId, lastEventId);
        if (anchor == null) {
            return List.of();
        }
        return notifications.findMissedAfter(recipientId, anchor.createdAt(), anchor.id(), REPLAY_LIMIT).stream()
                .map(NotificationResponse::from)
                .toList();
    }

    @Override
    public void registerPushSubscription(UUID userId, PushSubscriptionRequest request) {
        String p256dh = normalizeBase64Url(request.p256dh());
        String auth = normalizeBase64Url(request.auth());
        validatePushKeys(p256dh, auth);
        pushSubscriptions.upsert(
                UUID.randomUUID(),
                userId,
                request.endpoint().trim(),
                p256dh,
                auth,
                clamp(request.platform(), 24),
                Instant.now());
    }

    private static String normalizeBase64Url(String raw) {
        return raw.trim().replace("=", "");
    }

    private static void validatePushKeys(String p256dh, String auth) {
        try {
            byte[] pub = Base64.getUrlDecoder().decode(p256dh);
            if (pub.length != 65 || pub[0] != 0x04) {
                throw ProblemType.INVALID_INPUT.because("Invalid p256dh subscription key");
            }
            byte[] authBytes = Base64.getUrlDecoder().decode(auth);
            if (authBytes.length != 16) {
                throw ProblemType.INVALID_INPUT.because("Invalid auth subscription secret");
            }
        } catch (IllegalArgumentException _) {
            throw ProblemType.INVALID_INPUT.because("Malformed Web Push subscription key encoding");
        }
    }

    @Override
    public void removePushSubscription(UUID userId, String endpoint) {
        pushSubscriptions.deleteByUserIdAndEndpoint(userId, endpoint.trim());
    }

    @Override
    public DispatchNotificationResponse dispatchInternal(InternalDispatchNotificationRequest request) {
        List<UUID> recipients = resolveRecipients(request);
        if (recipients.isEmpty()) {
            return new DispatchNotificationResponse(0, false);
        }

        List<UUID> eligibleRecipients = filterDeduplicated(request.type(), request.actorId(), request.referenceId(), recipients);
        if (eligibleRecipients.isEmpty()) {
            return new DispatchNotificationResponse(0, true);
        }

        ActorMeta actor = resolveActorMeta(request.actorId(), request.actorName(), request.actorAvatar());
        String title = resolveTitle(request.type(), actor.name(), request.title());
        String body = clamp(request.body(), 280);
        Instant now = Instant.now();

        Map<UUID, UUID> insertedIds = bulkNotifications.insertBatch(
                eligibleRecipients,
                request.actorId(),
                actor.name(),
                actor.avatar(),
                request.type(),
                request.referenceId(),
                title,
                body,
                now);

        if (insertedIds.isEmpty()) {
            return new DispatchNotificationResponse(0, false);
        }

        try {
            redis.incrementExistingUnreadBatch(insertedIds.keySet());
        } catch (RuntimeException e) {
            log.warn("Failed to update cached unread counts in Redis for {} recipients", insertedIds.size(), e);
        }

        Map<UUID, NotificationResponse> offlineForPush = new LinkedHashMap<>();
        insertedIds.forEach((recipientId, notificationId) -> {
            NotificationResponse payload = new NotificationResponse(
                    notificationId,
                    request.actorId(),
                    actor.name(),
                    actor.avatar(),
                    request.type(),
                    request.referenceId(),
                    title,
                    body,
                    false,
                    now);
            if (streamRegistry.isOnline(recipientId)) {
                streamRegistry.emit(recipientId, payload);
            } else if (request.type().supportsWebPush()) {
                offlineForPush.put(recipientId, payload);
            }
        });

        if (!offlineForPush.isEmpty()) {
            webPush.sendBatch(offlineForPush);
        }

        return new DispatchNotificationResponse(insertedIds.size(), false);
    }

    @Override
    public void notifyNewFollower(UUID followerId, UUID targetId) {
        if (followerId.equals(targetId)) {
            return;
        }
        ActorMeta actor = resolveActorMeta(followerId, null, null);
        String actorLabel = actor.name() != null ? actor.name() : "Someone";
        dispatchInternal(new InternalDispatchNotificationRequest(
                NotificationType.NEW_FOLLOWER,
                followerId,
                actor.name(),
                actor.avatar(),
                followerId,
                clamp(actorLabel + " followed you", 120),
                "Tap to see people on SadaFM.",
                List.of(targetId)));
    }

    @Override
    public int pruneExpired() {
        Instant now = Instant.now();
        Instant readBefore = now.minus(Math.max(1, properties.retentionReadDays()), ChronoUnit.DAYS);
        Instant unreadBefore = now.minus(Math.max(1, properties.retentionUnreadDays()), ChronoUnit.DAYS);
        int deleted = notifications.deleteExpired(readBefore, unreadBefore);
        if (deleted > 0) {
            log.info("Pruned {} expired notification row(s)", deleted);
        }
        return deleted;
    }

    private List<UUID> resolveRecipients(InternalDispatchNotificationRequest request) {
        List<UUID> raw = (request.recipientIds() == null || request.recipientIds().isEmpty())
                && request.type() == NotificationType.HOST_WENT_LIVE
                ? follows.findFollowerIds(request.actorId())
                : request.recipientIds();
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        return raw.stream()
                .filter(id -> id != null && !id.equals(request.actorId()))
                .distinct()
                .toList();
    }

    private List<UUID> filterDeduplicated(
            NotificationType type, UUID actorId, @Nullable UUID referenceId, List<UUID> recipients) {
        Duration ttl = dedupTtl(type);
        if (ttl == null) {
            return recipients;
        }
        if (type == NotificationType.HOST_WENT_LIVE) {
            String key = NotificationService.buildDedupKey(type, actorId, referenceId, null);
            return tryClaimDedup(key, ttl) ? recipients : List.of();
        }
        List<UUID> allowed = new ArrayList<>(recipients.size());
        for (UUID recipientId : recipients) {
            String key = NotificationService.buildDedupKey(type, actorId, referenceId, recipientId);
            if (tryClaimDedup(key, ttl)) {
                allowed.add(recipientId);
            }
        }
        return allowed;
    }

    private boolean tryClaimDedup(String key, Duration ttl) {
        if (key.isEmpty()) {
            return true;
        }
        try {
            return redis.tryClaimDedup(key, ttl);
        } catch (RuntimeException e) {
            log.warn("Redis deduplication failed for {}; allowing notification through", key, e);
            return true;
        }
    }

    @Nullable
    private Duration dedupTtl(NotificationType type) {
        return switch (type) {
            case HOST_WENT_LIVE -> properties.dedupHostLiveTtl();
            case ROOM_DIRECT_INVITE -> properties.dedupDirectInviteTtl();
            case NEW_FOLLOWER -> properties.dedupNewFollowerTtl();
            case COMMENT_MENTION, COMMENT_REPLY -> null;
        };
    }

    private ActorMeta resolveActorMeta(UUID actorId, @Nullable String providedName, @Nullable String providedAvatar) {
        String name = clamp(providedName, 100);
        String avatar = clamp(providedAvatar, 256);
        if (name != null) {
            return new ActorMeta(name, avatar);
        }
        try {
            List<UserSummaryResponse> found = userService.getSummaries(List.of(actorId));
            if (!found.isEmpty()) {
                UserSummaryResponse summary = found.getFirst();
                return new ActorMeta(clamp(summary.displayName(), 100), clamp(summary.avatarUrl(), 256));
            }
        } catch (RuntimeException e) {
            log.debug("Could not enrich actor profile {} for notification", actorId, e);
        }
        return new ActorMeta(null, avatar);
    }

    private static String resolveTitle(NotificationType type, @Nullable String actorName, @Nullable String providedTitle) {
        String clamped = clamp(providedTitle, 120);
        if (clamped != null) {
            return clamped;
        }
        String actor = actorName != null ? actorName : "Someone";
        return switch (type) {
            case HOST_WENT_LIVE -> clamp(actor + " is live now", 120);
            case ROOM_DIRECT_INVITE -> clamp(actor + " invited you to a room", 120);
            case COMMENT_MENTION -> clamp(actor + " mentioned you", 120);
            case COMMENT_REPLY -> clamp(actor + " replied to your comment", 120);
            case NEW_FOLLOWER -> clamp(actor + " followed you", 120);
        };
    }

    @Nullable
    private ReplayAnchor parseAnchor(UUID recipientId, String lastEventId) {
        String trimmed = lastEventId.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        int sep = trimmed.indexOf('|');
        if (sep > 0 && sep < trimmed.length() - 1) {
            try {
                Instant createdAt = Instant.parse(trimmed.substring(0, sep));
                UUID id = UUID.fromString(trimmed.substring(sep + 1));
                return new ReplayAnchor(createdAt, id);
            } catch (RuntimeException _) {
                return null;
            }
        }
        try {
            UUID id = UUID.fromString(trimmed);
            return notifications.findByIdAndRecipientId(id, recipientId)
                    .map(row -> new ReplayAnchor(row.createdAt(), row.id()))
                    .orElse(null);
        } catch (IllegalArgumentException _) {
            return null;
        }
    }

    @Nullable
    private static String clamp(@Nullable String value, int maxLen) {
        if (value == null) {
            return null;
        }
        String trimmed = value.strip();
        if (trimmed.isEmpty()) {
            return null;
        }
        return trimmed.length() <= maxLen ? trimmed : trimmed.substring(0, maxLen);
    }

    private record ActorMeta(@Nullable String name, @Nullable String avatar) {
    }

    private record ReplayAnchor(Instant createdAt, UUID id) {
    }
}
