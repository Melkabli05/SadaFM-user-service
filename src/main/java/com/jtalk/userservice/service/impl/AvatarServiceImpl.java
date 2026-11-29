package com.sadafm.userservice.service.impl;

import com.sadafm.userservice.config.ProblemType;
import com.sadafm.userservice.config.UserProperties;
import com.sadafm.userservice.domain.event.UserProfileUpdatedEvent;
import com.sadafm.userservice.dto.ApiMapper;
import com.sadafm.userservice.dto.response.AvatarResponse;
import com.sadafm.userservice.dto.response.UserProfileResponse;
import com.sadafm.userservice.repository.UserAvatarRepository;
import com.sadafm.userservice.repository.UserLanguageRepository;
import com.sadafm.userservice.repository.UserRepository;
import com.sadafm.userservice.service.AvatarService;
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

    private final UserRepository users;
    private final UserAvatarRepository avatars;
    private final UserLanguageRepository languages;
    private final ApiMapper mapper;
    private final UserProperties properties;
    private final ApplicationEventPublisher<UserProfileUpdatedEvent> updated;

    @Override
    @Transactional
    public UserProfileResponse upload(UUID userId, String contentType, byte[] image) {
        var current = users.findByIdForUpdate(userId)
                .orElseThrow(() -> ProblemType.USER_NOT_FOUND.because("You have no profile yet: create it first"));
        var prepared = AvatarImages.prepare(contentType, image, properties.maxAvatarBytes());
        long version = System.currentTimeMillis();
        avatars.upsert(userId, prepared.contentType(), prepared.image(), version);
        var saved = users.update(current.withAvatar(AvatarImages.addressOf(userId, version)));
        updated.publishEvent(new UserProfileUpdatedEvent(saved));
        log.info("Saved the picture of {} ({} bytes)", userId, prepared.image().length);
        return mapper.toProfile(saved, languages.findByUserIdOrderByLanguageCode(userId));
    }

    @Override
    public Optional<AvatarResponse> find(UUID userId) {
        return avatars.findById(userId).map(row -> new AvatarResponse(row.contentType(), row.image(), row.version()));
    }
}
