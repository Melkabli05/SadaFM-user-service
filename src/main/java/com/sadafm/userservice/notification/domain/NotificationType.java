package com.sadafm.userservice.notification.domain;

/** Persistent notification types stored in {@code notifications_schema.notifications}. */
public enum NotificationType {
    HOST_WENT_LIVE,
    ROOM_DIRECT_INVITE,
    COMMENT_MENTION,
    COMMENT_REPLY,
    NEW_FOLLOWER;

    public boolean supportsWebPush() {
        return switch (this) {
            case HOST_WENT_LIVE, ROOM_DIRECT_INVITE, COMMENT_MENTION, NEW_FOLLOWER -> true;
            case COMMENT_REPLY -> false;
        };
    }
}
