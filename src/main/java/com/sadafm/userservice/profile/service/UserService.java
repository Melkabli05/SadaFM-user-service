package com.sadafm.userservice.profile.service;

import com.sadafm.userservice.profile.domain.User;
import com.sadafm.userservice.profile.dto.CreateProfileRequest;
import com.sadafm.userservice.profile.dto.DiscoveredUserResponse;
import com.sadafm.userservice.profile.dto.UpdateProfileRequest;
import com.sadafm.userservice.profile.dto.UserProfileResponse;
import com.sadafm.userservice.profile.dto.UserSummaryResponse;
import com.sadafm.userservice.shared.config.UserConstants;
import io.micronaut.core.annotation.NonNull;
import io.micronaut.core.annotation.Nullable;
import io.micronaut.validation.Validated;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

/** Profiles: create, read (cached), batch lookup for rooms, partial update, and typeahead search. */
@Validated
public interface UserService {

    /** Creates the caller's profile; the id is their token's subject. A user has one profile, so a second attempt is a 409. */
    UserProfileResponse createProfile(@NonNull UUID userId, @Valid @NotNull CreateProfileRequest request);

    UserProfileResponse getProfile(@NonNull UUID userId);

    /** The user, read through the cache; a missing or unknown id is the same 404 everywhere. */
    User getRequiredUser(@NonNull UUID userId);

    /**
     * Many users at once, in the order asked, duplicates collapsed and unknown ids left out. The cache is read in one pipelined round
     * trip and everything it lacks is loaded with one query, so a full room costs one of each, not one per participant.
     */
    List<User> findUsers(@NonNull Collection<UUID> userIds);

    List<UserSummaryResponse> getSummaries(@NonNull Collection<UUID> userIds);

    UserProfileResponse updateProfile(@NonNull UUID userId, @Valid @NotNull UpdateProfileRequest request);

    /** Whether {@code username} is free (or already belongs to {@code requesterId}). */
    boolean isUsernameAvailable(@NonNull UUID requesterId, @NotBlank String username);

    /**
     * Deletes the caller's account for good: the profile, their languages, every follow to or from them and every block they made or
     * received go with it (the database cascades), and the cached copies are dropped. Asking again for an account that is already gone is
     * not an error. They may sign up again afterwards. When {@code auth0Subject} is provided and Auth0 Management credentials are
     * configured, the external Auth0 identity is also removed after the local transaction commits.
     */
    void deleteAccount(@NonNull UUID userId, @Nullable String auth0Subject);

    default void deleteAccount(@NonNull UUID userId) {
        deleteAccount(userId, null);
    }

    /** Active users whose username or display name starts with {@code query}, never ones who blocked the caller or whom the caller blocked. */
    List<DiscoveredUserResponse> search(@NonNull UUID viewerId, @NotBlank String query,
                                     @Min(1) @Max(UserConstants.MAX_SEARCH_RESULTS) int size);
}
