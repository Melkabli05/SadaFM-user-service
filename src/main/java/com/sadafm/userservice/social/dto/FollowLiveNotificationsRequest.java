package com.sadafm.userservice.social.dto;

import io.micronaut.serde.annotation.Serdeable;
import jakarta.validation.constraints.NotNull;

@Serdeable.Deserializable
public record FollowLiveNotificationsRequest(@NotNull Boolean muted) {}
