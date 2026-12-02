package com.sadafm.userservice.notification.domain;

import com.sadafm.userservice.shared.config.UserConstants;
import io.micronaut.core.annotation.Nullable;
import io.micronaut.data.annotation.Id;
import io.micronaut.data.annotation.MappedEntity;
import io.micronaut.data.annotation.MappedProperty;

import java.time.Instant;
import java.util.UUID;

/** Persistent user notification stored in {@code notifications_schema.notifications}. */
@MappedEntity(value = "notifications", schema = UserConstants.NOTIFICATIONS_SCHEMA)
public record Notification(
        @Id UUID id,
        UUID recipientId,
        UUID actorId,
        @Nullable String actorName,
        @Nullable String actorAvatar,
        NotificationType type,
        @Nullable UUID referenceId,
        @Nullable String title,
        @Nullable String body,
        @MappedProperty("is_read") boolean read,
        Instant createdAt) {
}
