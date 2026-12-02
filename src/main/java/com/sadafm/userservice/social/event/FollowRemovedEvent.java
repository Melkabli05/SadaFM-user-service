package com.sadafm.userservice.social.event;

import java.util.UUID;

public record FollowRemovedEvent(UUID followerId, UUID targetId) {}
