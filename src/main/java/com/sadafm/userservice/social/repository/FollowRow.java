package com.sadafm.userservice.social.repository;

import com.sadafm.userservice.shared.config.UserConstants;
import io.micronaut.data.annotation.Id;
import io.micronaut.data.annotation.MappedEntity;

import java.util.UUID;

@MappedEntity(value = "follows", schema = UserConstants.SCHEMA)
record FollowRow(@Id UUID followerId, @Id UUID followingId) {}
