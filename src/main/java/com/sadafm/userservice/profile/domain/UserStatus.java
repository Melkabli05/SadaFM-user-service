package com.sadafm.userservice.profile.domain;

/** A suspended user keeps their profile but is left out of search and matchmaking and cannot be followed. */
public enum UserStatus {
    ACTIVE,
    SUSPENDED
}
