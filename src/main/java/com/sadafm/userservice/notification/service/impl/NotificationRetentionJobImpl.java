package com.sadafm.userservice.notification.service.impl;

import com.sadafm.userservice.notification.service.NotificationService;
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.scheduling.annotation.ExecuteOn;
import io.micronaut.scheduling.annotation.Scheduled;
import jakarta.inject.Singleton;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Singleton
@Slf4j
@RequiredArgsConstructor
class NotificationRetentionJobImpl {

    private final NotificationService notifications;

    @Scheduled(cron = "0 0 3 * * *")
    @ExecuteOn(TaskExecutors.BLOCKING)
    void pruneOldNotifications() {
        try {
            notifications.pruneExpired();
        } catch (RuntimeException e) {
            log.warn("Notification retention cleanup failed", e);
        }
    }
}
