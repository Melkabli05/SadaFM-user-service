package com.sadafm.userservice.notification.dto;

import io.micronaut.serde.annotation.Serdeable;

/** Unread notification badge count. */
@Serdeable.Serializable
public record UnreadCountResponse(long count) {
}
