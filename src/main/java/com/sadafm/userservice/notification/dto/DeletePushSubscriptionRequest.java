package com.sadafm.userservice.notification.dto;

import io.micronaut.serde.annotation.Serdeable;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** Deletes a browser Web Push subscription by endpoint URL. */
@Serdeable.Deserializable
public record DeletePushSubscriptionRequest(
        @NotBlank @Size(max = 2048) String endpoint) {
}
