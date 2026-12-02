package com.sadafm.userservice.profile.repository;

import com.sadafm.userservice.profile.event.UserDeletedEvent;
import com.sadafm.userservice.profile.event.UserProfileUpdatedEvent;
import io.micronaut.transaction.annotation.TransactionalEventListener;
import jakarta.inject.Singleton;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Brings Redis in line with what a transaction just committed. These run after the commit, so a write that rolls back never touches
 * Redis, and no Redis call holds a database connection. A Redis failure here is logged, never thrown: the change is already stored in the
 * source of truth, and the cache heals when its entry expires.
 */
@Singleton
@Slf4j
@RequiredArgsConstructor
class CacheSyncListener {

    private final UserRedisRepository profiles;

    @TransactionalEventListener
    void onProfileUpdated(UserProfileUpdatedEvent event) {
        try {
            profiles.put(event.user());
            profiles.announceUpdated(event.user());
        } catch (RuntimeException e) {
            log.warn("Profile {} saved, but its cached copy could not be replaced", event.user().id(), e);
        }
    }

    @TransactionalEventListener
    void onUserDeleted(UserDeletedEvent event) {
        try {
            profiles.evict(event.userId());
            profiles.announceDeleted(event.userId());
        } catch (RuntimeException e) {
            log.warn("Account {} deleted, but its cached profile could not be dropped", event.userId(), e);
        }
    }
}
