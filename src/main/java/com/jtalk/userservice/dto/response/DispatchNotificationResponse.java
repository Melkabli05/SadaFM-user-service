package com.sadafm.userservice.dto.response;

import io.micronaut.serde.annotation.Serdeable;

/** Result of an internal notification fan-out dispatch. */
@Serdeable.Serializable
public record DispatchNotificationResponse(int delivered, boolean deduplicated) {
}
