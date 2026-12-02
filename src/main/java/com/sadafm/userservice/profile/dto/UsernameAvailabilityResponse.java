package com.sadafm.userservice.profile.dto;

import io.micronaut.serde.annotation.Serdeable;

/** Whether a candidate username is available to the caller. */
@Serdeable.Serializable
public record UsernameAvailabilityResponse(String username, boolean available) {
}
