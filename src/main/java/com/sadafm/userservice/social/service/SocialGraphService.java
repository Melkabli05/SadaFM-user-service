package com.sadafm.userservice.social.service;

import com.sadafm.userservice.profile.dto.UserSummaryResponse;
import com.sadafm.userservice.shared.config.UserConstants;
import com.sadafm.userservice.social.dto.FollowListResponse;
import com.sadafm.userservice.social.dto.SocialStatsResponse;
import io.micronaut.core.annotation.NonNull;
import io.micronaut.validation.Validated;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;

import java.util.List;
import java.util.UUID;

/** Follows and blocks. PostgreSQL is the source of truth; the sets in Redis answer the questions a screen asks. */
@Validated
public interface SocialGraphService {

    boolean liveNotificationsMuted(@NonNull UUID followerId, @NonNull UUID targetId);

    void updateLiveNotificationsMuted(@NonNull UUID followerId, @NonNull UUID targetId, boolean muted);

    /** Idempotent. Refused for yourself, for a user who is gone or suspended, and when either user blocked the other. */
    void follow(@NonNull UUID followerId, @NonNull UUID targetId);

    /** Idempotent. */
    void unfollow(@NonNull UUID followerId, @NonNull UUID targetId);

    FollowListResponse followers(@NonNull UUID viewerId, @NonNull UUID userId, @Min(0) int page, @Min(1) @Max(UserConstants.MAX_PAGE_SIZE) int size);

    FollowListResponse following(@NonNull UUID viewerId, @NonNull UUID userId, @Min(0) int page, @Min(1) @Max(UserConstants.MAX_PAGE_SIZE) int size);

    /** Follower and following counts of {@code userId}, and how {@code viewerId} relates to them. */
    SocialStatsResponse stats(@NonNull UUID viewerId, @NonNull UUID userId);

    /** Idempotent. Also removes any follow between the two, in both directions. */
    void block(@NonNull UUID blockerId, @NonNull UUID targetId);

    /** Idempotent. */
    void unblock(@NonNull UUID blockerId, @NonNull UUID targetId);

    List<UserSummaryResponse> blockedUsers(@NonNull UUID blockerId);
}
