package com.sadafm.userservice.profile.service.impl;

import com.sadafm.userservice.profile.dto.ApiMapper;
import com.sadafm.userservice.profile.dto.AvatarResponse;
import com.sadafm.userservice.profile.dto.UserProfileResponse;
import com.sadafm.userservice.profile.event.UserProfileUpdatedEvent;
import com.sadafm.userservice.profile.repository.ProfileStore;
import com.sadafm.userservice.profile.service.AvatarService;
import com.sadafm.userservice.shared.config.ProblemType;
import com.sadafm.userservice.shared.config.UserProperties;
import io.micronaut.context.event.ApplicationEventPublisher;
import io.micronaut.transaction.annotation.Transactional;
import jakarta.inject.Singleton;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.util.Optional;
import java.util.UUID;

@Singleton
@Slf4j
@RequiredArgsConstructor
class AvatarServiceImpl implements AvatarService {

    private final ProfileStore store;
    private final ApiMapper mapper;
    private final UserProperties properties;
    private final ApplicationEventPublisher<UserProfileUpdatedEvent> updated;

    @Override
    @Transactional
    public UserProfileResponse upload(UUID userId, String contentType, byte[] image) {
        var current = store.findByIdForUpdate(userId)
                .orElseThrow(() -> ProblemType.USER_NOT_FOUND.because("You have no profile yet: create it first"));
        var prepared = AvatarImages.prepare(contentType, image, properties.maxAvatarBytes());
        long version = System.currentTimeMillis();
        store.saveAvatar(userId, prepared.contentType(), prepared.image(), version);
        var saved = store.update(current.withAvatar(AvatarImages.addressOf(userId, version)));
        updated.publishEvent(new UserProfileUpdatedEvent(saved));
        log.info("Saved the picture of {} ({} bytes)", userId, prepared.image().length);
        return mapper.toProfile(saved, store.findByUserIdOrderByLanguageCode(userId));
    }

    @Override
    public Optional<AvatarResponse> find(UUID userId) {
        return store.findAvatar(userId).map(row -> new AvatarResponse(row.contentType(), row.image(), row.version()));
    }
}
