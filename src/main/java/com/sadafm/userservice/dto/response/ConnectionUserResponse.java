package com.sadafm.userservice.dto.response;

import io.micronaut.core.annotation.Nullable;
import io.micronaut.serde.annotation.Serdeable;

import java.util.UUID;

/** One user entry in a followers or following list, enriched with how they relate to the caller. */
@Serdeable.Serializable
public record ConnectionUserResponse(
        UUID id,
        String username,
        String displayName,
        @Nullable String avatarUrl,
        @Nullable String countryCode,
        String nativeLanguage,
        boolean followedByMe,
        boolean followsMe) {
}