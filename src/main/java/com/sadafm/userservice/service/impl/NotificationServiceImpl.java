package com.sadafm.userservice.service.impl;

import com.sadafm.userservice.config.NotificationProperties;
import com.sadafm.userservice.config.ProblemType;
import com.sadafm.userservice.config.UserConstants;
import com.sadafm.userservice.domain.entity.Notification;
import com.sadafm.userservice.domain.enums.NotificationType;
import com.sadafm.userservice.dto.request.InternalDispatchNotificationRequest;
import com.sadafm.userservice.dto.request.PushSubscriptionRequest;
import com.sadafm.userservice.dto.response.DispatchNotificationResponse;
import com.sadafm.userservice.dto.response.NotificationResponse;
import com.sadafm.userservice.dto.response.UserSummaryResponse;
import com.sadafm.userservice.repository.BlockRepository;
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

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Gatherers;

@Singleton
@Slf4j
@RequiredArgsConstructor
class NotificationServiceImpl implements NotificationService {

    private static final Sort NEWEST_FIRST = Sort.of(Sort.Order.desc("createdAt"), Sort.Order.desc("id"));
    private static final int REPLAY_LIMIT = 100;
    private static final int BLOCK_QUERY_BATCH_SIZE = 1000;
    private static final Pattern AVATAR_PATTERN = Pattern.compile(UserConstants.AVATAR_PATTERN);

    private final NotificationRepository notifications;
    private final NotificationBulkRepository bulkNotifications;
    private final PushSubscriptionRepository pushSubscriptions;
    private final NotificationRedisRepository redis;
    private final FollowRepository follows;
    private final BlockRepository blocks;
    private final UserService userService;
    private final NotificationStreamRegistry streamRegistry;
    private final WebPushService webPush;
    private final NotificationProperties properties;

    @Override
    public CursoredPage<NotificationResponse> listInbox(
            UUID recipientId, int size, @Nullable Instant afterCreatedAt, @Nullable UUID afterId) {
        int clampedSize = Math.clamp(size, 1, 50);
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
        URI endpoint = validatePushEndpoint(request.endpoint());
        String p256dh = normalizeBase64Url(request.p256dh());
        String auth = normalizeBase64Url(request.auth());
        validatePushKeys(p256dh, auth);
        pushSubscriptions.upsert(
                UUID.randomUUID(),
                userId,
                endpoint.toString(),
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

        List<String> claimedDedupKeys = new ArrayList<>();
        List<UUID> eligibleRecipients = filterDeduplicated(
                request.type(), request.actorId(), request.referenceId(), recipients, claimedDedupKeys);
        if (eligibleRecipients.isEmpty()) {
            return new DispatchNotificationResponse(0, true);
        }

        ActorMeta actor = resolveActorMeta(request.actorId(), request.actorName(), request.actorAvatar());
        String title = resolveTitle(request.type(), actor.name(), request.title());
        String body = clamp(request.body(), 280);
        Instant now = Instant.now();

        Map<UUID, UUID> insertedIds;
        try {
            insertedIds = bulkNotifications.insertBatch(
                    eligibleRecipients,
                    request.actorId(),
                    actor.name(),
                    actor.avatar(),
                    request.type(),
                    request.referenceId(),
                    title,
                    body,
                    now);
        } catch (RuntimeException e) {
            releaseDedupQuietly(claimedDedupKeys);
            throw e;
        }

        if (insertedIds.isEmpty()) {
            releaseDedupQuietly(claimedDedupKeys);
            return new DispatchNotificationResponse(0, false);
        }

        incrementUnreadCacheQuietly(insertedIds.keySet());
        deliverRealTimeAndPush(
                insertedIds, request.actorId(), actor, request.type(), request.referenceId(), title, body, now);

        return new DispatchNotificationResponse(insertedIds.size(), false);
    }

    @Override
    public void notifyNewFollower(UUID followerId, UUID targetId) {
        if (followerId.equals(targetId)) {
            return;
        }
        dispatchInternal(new InternalDispatchNotificationRequest(
                NotificationType.NEW_FOLLOWER,
                followerId,
                null,
                null,
                followerId,
                null,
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
        List<UUID> candidates = raw.stream()
                .filter(id -> id != null && !id.equals(request.actorId()))
                .distinct()
                .toList();
        if (candidates.isEmpty()) {
            return List.of();
        }
        Set<UUID> blocked = findBlockedIds(request.actorId(), candidates);
        if (blocked.isEmpty()) {
            return candidates;
        }
        return candidates.stream()
                .filter(id -> !blocked.contains(id))
                .toList();
    }

    private void incrementUnreadCacheQuietly(Set<UUID> recipientIds) {
        try {
            redis.incrementExistingUnreadBatch(recipientIds);
        } catch (RuntimeException e) {
            log.warn("Failed to update cached unread counts in Redis for {} recipients", recipientIds.size(), e);
        }
    }

    private void deliverRealTimeAndPush(
            Map<UUID, UUID> insertedIds,
            UUID actorId,
            ActorMeta actor,
            NotificationType type,
            @Nullable UUID referenceId,
            String title,
            @Nullable String body,
            Instant now) {
        Map<UUID, NotificationResponse> pushTargets = new LinkedHashMap<>();
        insertedIds.forEach((recipientId, notificationId) -> {
            NotificationResponse payload = new NotificationResponse(
                    notificationId, actorId, actor.name(), actor.avatar(), type, referenceId, title, body, false, now);
            if (streamRegistry.isOnline(recipientId)) {
                streamRegistry.emit(recipientId, payload);
            }
            if (type.supportsWebPush()) {
                pushTargets.put(recipientId, payload);
            }
        });
        if (!pushTargets.isEmpty()) {
            webPush.sendBatch(pushTargets);
        }
    }

    private Set<UUID> findBlockedIds(UUID actorId, List<UUID> candidates) {
        return candidates.stream()
                .gather(Gatherers.windowFixed(BLOCK_QUERY_BATCH_SIZE))
                .map(batch -> blocks.findBlockedBetween(actorId, batch))
                .filter(Objects::nonNull)
                .flatMap(Collection::stream)
                .collect(Collectors.toSet());
    }

    private List<UUID> filterDeduplicated(
            NotificationType type,
            UUID actorId,
            @Nullable UUID referenceId,
            List<UUID> recipients,
            List<String> claimedDedupKeys) {
        Duration ttl = dedupTtl(type);
        if (ttl == null) {
            return recipients;
        }
        if (type == NotificationType.HOST_WENT_LIVE) {
            String key = NotificationService.buildDedupKey(type, actorId, referenceId, null);
            if (!tryClaimDedup(key, ttl)) {
                return List.of();
            }
            if (!key.isEmpty()) {
                claimedDedupKeys.add(key);
            }
            return recipients;
        }
        List<UUID> eligible = new ArrayList<>(recipients.size());
        for (UUID id : recipients) {
            String key = NotificationService.buildDedupKey(type, actorId, referenceId, id);
            if (tryClaimDedup(key, ttl)) {
                if (!key.isEmpty()) {
                    claimedDedupKeys.add(key);
                }
                eligible.add(id);
            }
        }
        return eligible;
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

    private void releaseDedupQuietly(List<String> keys) {
        for (String key : keys) {
            try {
                redis.clearDedup(key);
            } catch (RuntimeException e) {
                log.warn("Failed to release notification dedup key {}", key, e);
            }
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
        String avatar = sanitizeAvatar(providedAvatar);
        if (name != null) {
            return new ActorMeta(name, avatar);
        }
        try {
            List<UserSummaryResponse> found = userService.getSummaries(List.of(actorId));
            if (!found.isEmpty()) {
                UserSummaryResponse summary = found.getFirst();
                return new ActorMeta(clamp(summary.displayName(), 100), sanitizeAvatar(summary.avatarUrl()));
            }
        } catch (RuntimeException e) {
            log.debug("Could not enrich actor profile {} for notification", actorId, e);
        }
        return new ActorMeta(null, avatar);
    }

    @Nullable
    private static String sanitizeAvatar(@Nullable String rawAvatar) {
        String clamped = clamp(rawAvatar, 256);
        if (clamped == null || !AVATAR_PATTERN.matcher(clamped).matches()) {
            return null;
        }
        return clamped;
    }

    static URI validatePushEndpoint(@Nullable String rawEndpoint) {
        if (rawEndpoint == null) {
            throw ProblemType.INVALID_INPUT.because("Push subscription endpoint is required");
        }
        String trimmed = rawEndpoint.trim();
        if (trimmed.isEmpty() || trimmed.length() > 2048) {
            throw ProblemType.INVALID_INPUT.because("Invalid push subscription endpoint URL");
        }
        URI uri;
        try {
            uri = URI.create(trimmed);
        } catch (IllegalArgumentException _) {
            throw ProblemType.INVALID_INPUT.because("Invalid push subscription endpoint URL");
        }
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getUserInfo() != null) {
            throw ProblemType.INVALID_INPUT.because("Push subscription endpoint must use https without userinfo");
        }
        int port = uri.getPort();
        if (port != -1 && port != 443) {
            throw ProblemType.INVALID_INPUT.because("Push subscription endpoint must use default HTTPS port");
        }
        String rawHost = uri.getHost();
        if (rawHost == null || rawHost.isBlank()) {
            throw ProblemType.INVALID_INPUT.because("Push subscription endpoint must include a valid host");
        }
        String host = normalizeHost(rawHost);
        if (isDisallowedHostname(host)) {
            throw ProblemType.INVALID_INPUT.because("Push subscription endpoint host is not allowed");
        }
        try {
            for (InetAddress address : InetAddress.getAllByName(host)) {
                if (!isPublicUnicastAddress(address)) {
                    throw ProblemType.INVALID_INPUT.because("Push subscription endpoint must resolve to a public address");
                }
            }
        } catch (UnknownHostException _) {
            // Single-label hostnames cannot be public Web Push endpoints; external hostnames remain testable offline.
            if (!host.contains(".")) {
                throw ProblemType.INVALID_INPUT.because("Push subscription endpoint host is not allowed");
            }
        }
        return uri;
    }

    private static String normalizeHost(String rawHost) {
        String host = rawHost;
        if (host.startsWith("[") && host.endsWith("]") && host.length() > 2) {
            host = host.substring(1, host.length() - 1);
        }
        while (host.endsWith(".")) {
            host = host.substring(0, host.length() - 1);
        }
        return host.toLowerCase(Locale.ROOT);
    }

    private static boolean isDisallowedHostname(String host) {
        return host.isEmpty()
                || host.equals("localhost")
                || host.endsWith(".localhost")
                || host.endsWith(".local")
                || host.endsWith(".internal")
                || host.endsWith(".arpa")
                || host.endsWith(".home")
                || host.endsWith(".lan");
    }

    private static boolean isPublicUnicastAddress(InetAddress address) {
        if (address.isAnyLocalAddress()
                || address.isLoopbackAddress()
                || address.isLinkLocalAddress()
                || address.isSiteLocalAddress()
                || address.isMulticastAddress()) {
            return false;
        }
        byte[] bytes = address.getAddress();
        if (bytes.length == 4) {
            int b0 = bytes[0] & 0xFF;
            int b1 = bytes[1] & 0xFF;
            if (b0 == 0 || b0 >= 240) {
                return false;
            }
            if (b0 == 100 && (b1 & 0xC0) == 64) {
                return false;
            }
            return !(b0 == 198 && (b1 & 0xFE) == 18);
        }
        if (bytes.length == 16) {
            // Unique Local IPv6 Addresses (fc00::/7)
            return (bytes[0] & 0xFE) != 0xFC;
        }
        return false;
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