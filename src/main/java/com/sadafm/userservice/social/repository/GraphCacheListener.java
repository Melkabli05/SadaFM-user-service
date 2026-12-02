package com.sadafm.userservice.social.repository;

import com.sadafm.userservice.profile.event.UserDeletedEvent;
import com.sadafm.userservice.social.event.FollowGraphInvalidated;
import io.micronaut.transaction.annotation.TransactionalEventListener;
import jakarta.inject.Singleton;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

@Singleton
@Slf4j
@RequiredArgsConstructor
class GraphCacheListener {
    private final SocialGraphRedisRepository graph;

    @TransactionalEventListener
    void onUserDeleted(UserDeletedEvent event) {
        try {
            Set<UUID> affected = new HashSet<>(event.neighbours());
            affected.add(event.userId());
            graph.evict(affected);
        } catch (RuntimeException e) {
            log.warn("Account {} deleted, but the cached follow graphs of its neighbours could not be dropped", event.userId(), e);
        }
    }

    @TransactionalEventListener
    void onGraphInvalidated(FollowGraphInvalidated event) {
        try {
            graph.evict(event.userIds());
        } catch (RuntimeException e) {
            log.warn("Could not drop the cached follow graphs of {}", event.userIds(), e);
        }
    }
}
