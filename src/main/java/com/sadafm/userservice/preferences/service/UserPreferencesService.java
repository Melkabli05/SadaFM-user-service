package com.sadafm.userservice.preferences.service;

import com.sadafm.userservice.preferences.dto.UserPreferences;
import io.micronaut.json.tree.JsonNode;

import java.util.UUID;

public interface UserPreferencesService {
    UserPreferences get(UUID userId);
    UserPreferences patch(UUID userId, JsonNode patch);
    UserPreferences reset(UUID userId);
}
