package com.sadafm.userservice.dto.response;

import com.sadafm.userservice.domain.entity.Notification;
import com.sadafm.userservice.domain.enums.NotificationType;
import io.micronaut.core.annotation.Nullable;
import io.micronaut.serde.annotation.Serdeable;

import java.time.Instant;
import java.util.UUID;

/** User-facing notification item returned by the inbox API and SSE stream. */
@Serdeable.Serializable
public record NotificationResponse(
        UUID id,
        UUID actorId,
        @Nullable String actorName,
        @Nullable String actorAvatar,
        NotificationType type,
        @Nullable UUID referenceId,
        @Nullable String title,
        @Nullable String body,
        boolean read,
        Instant createdAt) {

    public static NotificationResponse from(Notification entity) {
        return new NotificationResponse(
                entity.id(),
                entity.actorId(),
                entity.actorName(),
                entity.actorAvatar(),
                entity.type(),
                entity.referenceId(),
                entity.title(),
                entity.body(),
                entity.read(),
                entity.createdAt());
    }
}
