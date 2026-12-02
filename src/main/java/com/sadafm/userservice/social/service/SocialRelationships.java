package com.sadafm.userservice.social.service;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface SocialRelationships {
    List<UUID> findNeighbours(UUID userId);
    boolean existsFollow(UUID followerId, UUID targetId);
    List<UUID> findFollowerIds(UUID userId);
    List<UUID> findBlockedBetween(UUID userId, Collection<UUID> candidates);
}
