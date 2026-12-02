package com.sadafm.userservice.notification.domain;

import io.micronaut.core.annotation.Nullable;

import java.util.UUID;

public final class NotificationDeduplication {
    private NotificationDeduplication() {}

    public static String buildDedupKey(NotificationType type, UUID actorId, @Nullable UUID referenceId, @Nullable UUID singleRecipientId) {
        return switch (type) {
            case HOST_WENT_LIVE -> referenceId != null
                    ? "host-live:" + actorId + ":" + referenceId
                    : "host-live:" + actorId;
            case ROOM_DIRECT_INVITE -> "room-invite:" + referenceId + ":" + singleRecipientId;
            case NEW_FOLLOWER -> "new-follower:" + actorId + ":" + singleRecipientId;
            case COMMENT_MENTION, COMMENT_REPLY -> "";
        };
    }
}
