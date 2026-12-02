package com.sadafm.userservice.preferences.repository;

import com.sadafm.userservice.preferences.dto.UserPreferences;
import io.micronaut.data.annotation.DateUpdated;
import io.micronaut.data.annotation.Id;
import io.micronaut.data.annotation.MappedEntity;
import io.micronaut.data.annotation.TypeDef;
import io.micronaut.data.model.DataType;

import java.time.Instant;
import java.util.UUID;

@MappedEntity(value = "user_preferences", schema = "user_service")
record PreferencesRow(@Id UUID userId, @TypeDef(type = DataType.JSON) UserPreferences preferences,
                      @DateUpdated Instant updatedAt) {}
