package com.sadafm.userservice.service.impl;

import com.sadafm.userservice.domain.event.NewFollowerEvent;
import com.sadafm.userservice.domain.event.UserDeletedEvent;
import com.sadafm.userservice.repository.FollowRepository;
import com.sadafm.userservice.repository.NotificationRedisRepository;
import com.sadafm.userservice.repository.NotificationRepository;
import com.sadafm.userservice.repository.PushSubscriptionRepository;
import com.sadafm.userservice.service.NotificationService;
import io.micronaut.runtime.event.annotation.EventListener;
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.scheduling.annotation.Async;
import io.micronaut.transaction.annotation.TransactionalEventListener;
import jakarta.inject.Singleton;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Singleton
@Slf4j
@RequiredArgsConstructor
class NewFollowerNotificationListenerImpl {

    private final NotificationService notifications;
    private final FollowRepository follows;
    private final NotificationRepository notificationRepository;
    private final PushSubscriptionRepository pushSubscriptions;
    private final NotificationRedisRepository redis;

    @EventListener
    @Async(TaskExecutors.BLOCKING)
    void onNewFollower(NewFollowerEvent event) {
        try {
            if (!follows.existsFollow(event.followerId(), event.targetId())) {
                return;
            }
            notifications.notifyNewFollower(event.followerId(), event.targetId());
        } catch (RuntimeException e) {
            log.warn("Could not dispatch NEW_FOLLOWER notification {} -> {}", event.followerId(), event.targetId(), e);
        }
    }

    @TransactionalEventListener
    void onUserDeleted(UserDeletedEvent event) {
        try {
            pushSubscriptions.deleteByUserId(event.userId());
            notificationRepository.deleteByRecipientId(event.userId());
            redis.setUnreadCount(event.userId(), 0L);
        } catch (RuntimeException e) {
            log.warn("Could not clean up notifications for deleted user {}", event.userId(), e);
        }
    }
}