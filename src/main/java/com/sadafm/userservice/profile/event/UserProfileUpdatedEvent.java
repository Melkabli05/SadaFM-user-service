package com.sadafm.userservice.profile.event;

import com.sadafm.userservice.profile.domain.User;

/**
 * A profile was created or changed (published inside the transaction). After the commit the cached copy is replaced and the change is
 * announced on Redis, so other services drop what they cached about this user.
 */
public record UserProfileUpdatedEvent(User user) {
}
