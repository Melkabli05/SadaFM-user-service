package com.sadafm.userservice.notification.dto;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.serde.annotation.Serdeable;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** Browser Web Push VAPID subscription payload. */
@Serdeable.Deserializable
public record PushSubscriptionRequest(
        @NotBlank @Size(max = 2048) @Pattern(regexp = "^https://\\S+$", message = "must be an https URL") String endpoint,
        @NotBlank @Size(max = 256) String p256dh,
        @NotBlank @Size(max = 128) String auth,
        @Nullable @Size(max = 24) String platform) {
}
