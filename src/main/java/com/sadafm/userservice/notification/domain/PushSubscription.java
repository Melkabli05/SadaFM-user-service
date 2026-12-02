package com.sadafm.userservice.notification.domain;

import com.sadafm.userservice.shared.config.UserConstants;
import io.micronaut.core.annotation.Nullable;
import io.micronaut.data.annotation.Id;
import io.micronaut.data.annotation.MappedEntity;

import java.time.Instant;
import java.util.UUID;

/** Browser Web Push VAPID subscription stored in {@code notifications_schema.push_subscriptions}. */
@MappedEntity(value = "push_subscriptions", schema = UserConstants.NOTIFICATIONS_SCHEMA)
public record PushSubscription(
        @Id UUID id,
        UUID userId,
        String endpoint,
        String p256dhKey,
        String authSecret,
        @Nullable String platform,
        Instant createdAt) {
}
