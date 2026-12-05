package com.sadafm.userservice.preferences.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.micronaut.core.annotation.Nullable;
import io.micronaut.serde.annotation.Serdeable;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

@Serdeable
public record UserPreferences(
        @Nullable Theme theme,
        @Nullable Language uiLanguage,
        @JsonInclude(JsonInclude.Include.ALWAYS)
        @Nullable @Size(max = 25) List<@NotNull @Pattern(regexp = "[a-z]{2,3}([_-][a-zA-Z0-9]{2,8})*") String> roomLanguages,
        @Nullable @Valid Notifications notifications,
        @Nullable @Valid Privacy privacy) {

    public static final UserPreferences DEFAULT = new UserPreferences(null, null, null, null, null);

    public UserPreferences {
        theme = theme == null ? Theme.SYSTEM : theme;
        uiLanguage = uiLanguage == null ? Language.en : uiLanguage;
        roomLanguages = roomLanguages == null ? List.of() : Collections.unmodifiableList(new ArrayList<>(roomLanguages));
        notifications = notifications == null ? new Notifications(null, null, null, null, null, null, null) : notifications;
        privacy = privacy == null ? new Privacy(null, null) : privacy;
    }

    @Serdeable
    public enum Theme { SYSTEM, LIGHT, DARK }

    @Serdeable
    public enum Language { en, fr, ar }

    @Serdeable
    public enum RoomInvites { EVERYONE, FOLLOWING, NOBODY }

    @Serdeable
    public record Notifications(
            @Nullable Boolean hostWentLive,
            @Nullable Boolean roomDirectInvite,
            @Nullable Boolean commentMentions,
            @Nullable Boolean newFollower,
            @Nullable Boolean stageHandRaiseSound,
            @Nullable Boolean stageHandRaiseVibration,
            @Nullable @Valid QuietHours quietHours) {
        public Notifications {
            hostWentLive = hostWentLive == null || hostWentLive;
            roomDirectInvite = roomDirectInvite == null || roomDirectInvite;
            commentMentions = commentMentions == null || commentMentions;
            newFollower = newFollower == null || newFollower;
            stageHandRaiseSound = stageHandRaiseSound == null || stageHandRaiseSound;
            stageHandRaiseVibration = stageHandRaiseVibration != null && stageHandRaiseVibration;
        }
    }

    @Serdeable
    public record QuietHours(@NotNull LocalTime start, @NotNull LocalTime end, @NotNull String timezone) {
        public QuietHours {
            if (timezone != null && !ZoneId.getAvailableZoneIds().contains(timezone)) {
                throw new IllegalArgumentException("Expected an IANA timezone");
            }
        }
    }

    @Serdeable
    public record Privacy(@Nullable RoomInvites allowRoomInvites, @Nullable Boolean showOnlineStatus) {
        public Privacy {
            allowRoomInvites = allowRoomInvites == null ? RoomInvites.EVERYONE : allowRoomInvites;
            showOnlineStatus = showOnlineStatus == null || showOnlineStatus;
        }
    }
}
