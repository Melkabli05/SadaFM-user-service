package com.sadafm.userservice.notification.dto;

import com.sadafm.userservice.notification.domain.NotificationType;
import io.micronaut.core.annotation.Nullable;
import io.micronaut.serde.annotation.Serdeable;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.List;
import java.util.UUID;

/** Internal dispatch payload sent by {@code live-communication-service} to persist and deliver notifications. */
@Serdeable.Deserializable
public record InternalDispatchNotificationRequest(
        @NotNull NotificationType type,
        @NotNull UUID actorId,
        @Nullable @Size(max = 100) String actorName,
        @Nullable @Size(max = 256) String actorAvatar,
        @Nullable UUID referenceId,
        @Nullable @Size(max = 120) String title,
        @Nullable @Size(max = 280) String body,
        @Nullable @Size(max = 5000) List<UUID> recipientIds) {
}
