package com.sadafm.userservice.notification.web;

import com.sadafm.userservice.notification.config.NotificationProperties;
import com.sadafm.userservice.notification.dto.DispatchNotificationResponse;
import com.sadafm.userservice.notification.dto.InternalDispatchNotificationRequest;
import com.sadafm.userservice.notification.service.NotificationService;
import io.micronaut.core.annotation.Nullable;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.annotation.Body;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Header;
import io.micronaut.http.annotation.Post;
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.scheduling.annotation.ExecuteOn;
import io.micronaut.security.annotation.Secured;
import io.micronaut.security.rules.SecurityRule;
import io.micronaut.validation.Validated;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * Service-to-service notification dispatch endpoint called by {@code live-communication-service}.
 * Never exposed via Vercel rewrites; authenticated via {@code X-Internal-Service-Secret} with dual-secret rotation.
 */
@Controller("/api/v1/notifications/internal")
@Secured(SecurityRule.IS_ANONYMOUS)
@ExecuteOn(TaskExecutors.BLOCKING)
@Validated
@RequiredArgsConstructor
class InternalNotificationController {

    private final NotificationService notifications;
    private final NotificationProperties properties;

    @Post("/dispatch")
    HttpResponse<DispatchNotificationResponse> dispatch(
            @Nullable @Header("X-Internal-Service-Secret") String providedSecret,
            @Body @Valid InternalDispatchNotificationRequest request) {
        if (!isAuthorized(providedSecret)) {
            return HttpResponse.unauthorized();
        }
        return HttpResponse.ok(notifications.dispatchInternal(request));
    }

    private boolean isAuthorized(@Nullable String providedSecret) {
        if (providedSecret == null || providedSecret.isBlank()) {
            return false;
        }
        return matchesSecret(providedSecret, properties.internalSecret())
                || matchesSecret(providedSecret, properties.previousInternalSecret());
    }

    private static boolean matchesSecret(String provided, @Nullable String expected) {
        if (expected == null || expected.isBlank()) {
            return false;
        }
        return MessageDigest.isEqual(
                provided.getBytes(StandardCharsets.UTF_8),
                expected.getBytes(StandardCharsets.UTF_8));
    }
}
