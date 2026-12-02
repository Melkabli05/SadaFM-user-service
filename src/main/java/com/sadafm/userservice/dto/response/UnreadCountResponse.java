package com.sadafm.userservice.dto.response;

import io.micronaut.serde.annotation.Serdeable;

/** Unread notification badge count. */
@Serdeable.Serializable
public record UnreadCountResponse(long count) {
}
