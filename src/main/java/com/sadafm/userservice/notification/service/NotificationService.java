package com.sadafm.userservice.notification.service;

import com.sadafm.userservice.notification.domain.NotificationType;
import com.sadafm.userservice.notification.dto.InternalDispatchNotificationRequest;
import com.sadafm.userservice.notification.dto.PushSubscriptionRequest;
import com.sadafm.userservice.notification.dto.DispatchNotificationResponse;
import com.sadafm.userservice.notification.dto.NotificationResponse;
import io.micronaut.core.annotation.Nullable;
import io.micronaut.data.model.CursoredPage;
import io.micronaut.validation.Validated;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Validated
public interface NotificationService {

    CursoredPage<NotificationResponse> listInbox(
            @NotNull UUID recipientId,
            int size,
            @Nullable Instant afterCreatedAt,
            @Nullable UUID afterId);

    long unreadCount(@NotNull UUID recipientId);

    void markRead(@NotNull UUID recipientId, @NotNull UUID notificationId);

    void markAllRead(@NotNull UUID recipientId);

    void deleteNotification(@NotNull UUID recipientId, @NotNull UUID notificationId);

    void clearNotifications(@NotNull UUID recipientId, @Nullable String filter);

    List<NotificationResponse> replayMissed(@NotNull UUID recipientId, @NotBlank String lastEventId);

    void registerPushSubscription(@NotNull UUID userId, @Valid @NotNull PushSubscriptionRequest request);

    void removePushSubscription(@NotNull UUID userId, @NotBlank String endpoint);

    DispatchNotificationResponse dispatchInternal(@Valid @NotNull InternalDispatchNotificationRequest request);

    void notifyNewFollower(@NotNull UUID followerId, @NotNull UUID targetId);

    int pruneExpired();

    static String formatSseEventId(NotificationResponse notification) {
        return notification.createdAt().toString() + "|" + notification.id();
    }

    static String buildDedupKey(NotificationType type, UUID actorId, @Nullable UUID referenceId, @Nullable UUID singleRecipientId) {
        return switch (type) {
            case HOST_WENT_LIVE -> referenceId != null
                    ? "host-live:" + actorId + ":" + referenceId
                    : "host-live:" + actorId;
            case ROOM_DIRECT_INVITE -> "room-invite:" + referenceId + ":" + singleRecipientId;
            case NEW_FOLLOWER -> "new-follower:" + actorId + ":" + singleRecipientId;
            case COMMENT_MENTION, COMMENT_REPLY -> "";
        };
    }
}