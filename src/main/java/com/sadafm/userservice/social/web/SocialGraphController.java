package com.sadafm.userservice.social.web;

import com.sadafm.userservice.profile.dto.UserSummaryResponse;
import com.sadafm.userservice.shared.config.UserConstants;
import com.sadafm.userservice.shared.security.CurrentUser;
import com.sadafm.userservice.social.dto.FollowListResponse;
import com.sadafm.userservice.social.dto.FollowLiveNotificationsRequest;
import com.sadafm.userservice.social.dto.FollowLiveNotificationsResponse;
import com.sadafm.userservice.social.dto.SocialStatsResponse;
import com.sadafm.userservice.social.service.SocialGraphService;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.annotation.Body;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Delete;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.annotation.Patch;
import io.micronaut.http.annotation.Post;
import io.micronaut.http.annotation.QueryValue;
import io.micronaut.http.annotation.Status;
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.scheduling.annotation.ExecuteOn;
import io.micronaut.security.annotation.Secured;
import io.micronaut.security.rules.SecurityRule;
import io.micronaut.validation.Validated;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.RequiredArgsConstructor;

import java.util.List;
import java.util.UUID;

/** Follows and blocks. Both are idempotent: asking for what is already true succeeds. */
@Controller("/api/v1/users")
@Secured(SecurityRule.IS_AUTHENTICATED)
@ExecuteOn(TaskExecutors.VIRTUAL)
@Validated
@RequiredArgsConstructor
class SocialGraphController {

    private final SocialGraphService graph;

    @Get("/{userId}/follow/live-notifications")
    FollowLiveNotificationsResponse liveNotifications(UUID userId, @CurrentUser UUID callerId) {
        return new FollowLiveNotificationsResponse(graph.liveNotificationsMuted(callerId, userId));
    }

    @Patch("/{userId}/follow/live-notifications")
    @Status(HttpStatus.NO_CONTENT)
    void updateLiveNotifications(UUID userId, @CurrentUser UUID callerId,
                                 @Body @Valid FollowLiveNotificationsRequest request) {
        graph.updateLiveNotificationsMuted(callerId, userId, request.muted());
    }

    @Post("/{userId}/follow")
    @Status(HttpStatus.NO_CONTENT)
    void follow(UUID userId, @CurrentUser UUID callerId) {
        graph.follow(callerId, userId);
    }

    @Delete("/{userId}/follow")
    @Status(HttpStatus.NO_CONTENT)
    void unfollow(UUID userId, @CurrentUser UUID callerId) {
        graph.unfollow(callerId, userId);
    }

    /** Newest follow first. {@code page} counts from 0. */
    @Get("/{userId}/followers")
    FollowListResponse followers(UUID userId,
                                 @CurrentUser UUID viewerId,
                                 @QueryValue(defaultValue = "0") @Min(0) int page,
                                 @QueryValue(defaultValue = "20") @Min(1) @Max(UserConstants.MAX_PAGE_SIZE) int size) {
        return graph.followers(viewerId, userId, page, size);
    }

    @Get("/{userId}/following")
    FollowListResponse following(UUID userId,
                                 @CurrentUser UUID viewerId,
                                 @QueryValue(defaultValue = "0") @Min(0) int page,
                                 @QueryValue(defaultValue = "20") @Min(1) @Max(UserConstants.MAX_PAGE_SIZE) int size) {
        return graph.following(viewerId, userId, page, size);
    }

    @Get("/{userId}/social")
    SocialStatsResponse stats(UUID userId, @CurrentUser UUID callerId) {
        return graph.stats(callerId, userId);
    }

    @Post("/{userId}/block")
    @Status(HttpStatus.NO_CONTENT)
    void block(UUID userId, @CurrentUser UUID callerId) {
        graph.block(callerId, userId);
    }

    @Delete("/{userId}/block")
    @Status(HttpStatus.NO_CONTENT)
    void unblock(UUID userId, @CurrentUser UUID callerId) {
        graph.unblock(callerId, userId);
    }

    @Get("/me/blocks")
    List<UserSummaryResponse> blockedUsers(@CurrentUser UUID callerId) {
        return graph.blockedUsers(callerId);
    }
}
