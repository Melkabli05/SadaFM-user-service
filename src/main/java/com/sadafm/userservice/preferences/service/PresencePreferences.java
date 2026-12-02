package com.sadafm.userservice.preferences.service;

import java.util.List;
import java.util.UUID;

public interface PresencePreferences {
    List<UUID> visibleUsers(List<UUID> userIds);
}
