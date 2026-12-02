package com.sadafm.userservice.notification.config;

import io.micronaut.context.annotation.ConfigurationProperties;
import io.micronaut.core.annotation.Nullable;
import io.micronaut.core.bind.annotation.Bindable;

import java.time.Duration;

/** Tunables and secrets for notifications, SSE streaming, deduplication, and VAPID Web Push. */
@ConfigurationProperties("notifications")
public record NotificationProperties(
        @Nullable String internalSecret,
        @Nullable String previousInternalSecret,
        @Nullable String vapidPublicKey,
        @Nullable String vapidPrivateKey,
        @Bindable(defaultValue = "mailto:notifications@sadafm.app") String vapidSubject,
        @Bindable(defaultValue = "16") int maxPushConcurrency,
        @Bindable(defaultValue = "PT30M") Duration dedupHostLiveTtl,
        @Bindable(defaultValue = "PT5M") Duration dedupDirectInviteTtl,
        @Bindable(defaultValue = "PT24H") Duration dedupNewFollowerTtl,
        @Bindable(defaultValue = "PT1H") Duration unreadCacheTtl,
        @Bindable(defaultValue = "PT25S") Duration sseHeartbeatInterval,
        @Bindable(defaultValue = "14") int retentionReadDays,
        @Bindable(defaultValue = "30") int retentionUnreadDays) {
}
