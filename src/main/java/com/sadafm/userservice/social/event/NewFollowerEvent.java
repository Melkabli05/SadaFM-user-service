package com.sadafm.userservice.social.event;

import java.util.UUID;

/** Published in-process when {@code followerId} begins following {@code targetId}. */
public record NewFollowerEvent(UUID followerId, UUID targetId) {
}
