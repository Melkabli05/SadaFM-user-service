package com.sadafm.userservice.social.repository;

import com.sadafm.userservice.social.service.SocialRelationships;
import jakarta.inject.Singleton;
import lombok.RequiredArgsConstructor;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

@Singleton
@RequiredArgsConstructor
class RelationshipQueries implements SocialRelationships {
    private final FollowRepository follows;
    private final BlockRepository blocks;

    public List<UUID> findNeighbours(UUID userId) {
        return follows.findNeighbours(userId);
    }

    public boolean existsFollow(UUID followerId, UUID targetId) {
        return follows.existsFollow(followerId, targetId);
    }

    public List<UUID> findFollowerIds(UUID userId) {
        return follows.findFollowerIds(userId);
    }

    public List<UUID> findBlockedBetween(UUID userId, Collection<UUID> candidates) {
        return blocks.findBlockedBetween(userId, candidates);
    }
}
