package com.sadafm.userservice.social.repository;

import com.sadafm.userservice.shared.config.UserConstants;
import io.micronaut.data.annotation.Id;
import io.micronaut.data.annotation.MappedEntity;

import java.util.UUID;

@MappedEntity(value = "blocks", schema = UserConstants.SCHEMA)
record BlockRow(@Id UUID blockerId, @Id UUID blockedId) {}
