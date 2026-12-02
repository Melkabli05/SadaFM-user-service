package com.sadafm.userservice.profile.service;

import com.sadafm.userservice.profile.dto.UserSummaryResponse;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public interface ProfileDirectory {
    List<UserSummaryResponse> getSummaries(Collection<UUID> userIds);
    Map<UUID, Boolean> activeStatuses(Collection<UUID> userIds);
    void requireProfile(UUID userId);
}
