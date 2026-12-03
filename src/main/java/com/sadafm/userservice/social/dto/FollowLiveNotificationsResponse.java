package com.sadafm.userservice.social.dto;

import io.micronaut.serde.annotation.Serdeable;

@Serdeable.Serializable
public record FollowLiveNotificationsResponse(boolean muted) {}
