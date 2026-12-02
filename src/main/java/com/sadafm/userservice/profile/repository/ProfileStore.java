package com.sadafm.userservice.profile.repository;

import com.sadafm.userservice.profile.domain.DiscoveredUser;
import com.sadafm.userservice.profile.domain.User;
import com.sadafm.userservice.profile.domain.UserAvatar;
import com.sadafm.userservice.profile.domain.UserLanguage;
import jakarta.inject.Singleton;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Singleton
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class ProfileStore {
    private final UserRepository users;
    private final UserLanguageRepository languages;
    private final UserAvatarRepository avatars;
    private final UserRedisRepository cache;

    public boolean existsByUsername(String username) {
        return users.existsByUsername(username);
    }

    public boolean existsByUsernameAndIdNot(String username, UUID id) {
        return users.existsByUsernameAndIdNot(username, id);
    }

    public Optional<User> findByIdForUpdate(UUID id) {
        return users.findByIdForUpdate(id);
    }

    public Optional<Instant> findUsernameChangedAt(UUID userId) {
        return users.findUsernameChangedAt(userId);
    }

    public void markUsernameChanged(UUID userId) {
        users.markUsernameChanged(userId);
    }

    public List<User> findByIdIn(Collection<UUID> ids) {
        return users.findByIdIn(ids);
    }

    public List<DiscoveredUser> searchByPrefix(UUID viewerId, String rangeStart, String rangeEnd, int limit) {
        return users.searchByPrefix(viewerId, rangeStart, rangeEnd, limit);
    }

    public List<DiscoveredUser> findMatches(UUID viewerId, Collection<String> partnerNatives, Collection<String> partnerLearns, int limit) {
        return users.findMatches(viewerId, partnerNatives, partnerLearns, limit);
    }

    public List<DiscoveredUser> findMatchesAfter(UUID viewerId, Collection<String> partnerNatives, Collection<String> partnerLearns, Instant afterCreatedAt, UUID afterId, int limit) {
        return users.findMatchesAfter(viewerId, partnerNatives, partnerLearns, afterCreatedAt, afterId, limit);
    }

    public boolean existsById(UUID id) {
        return users.existsById(id);
    }

    public Optional<User> findById(UUID id) {
        return users.findById(id);
    }

    public User save(User entity) {
        return users.save(entity);
    }

    public User update(User entity) {
        return users.update(entity);
    }

    public void deleteById(UUID id) {
        users.deleteById(id);
    }

    public List<UserLanguage> findByUserIdOrderByLanguageCode(UUID userId) {
        return languages.findByUserIdOrderByLanguageCode(userId);
    }

    public Optional<UserLanguage> findByUserIdAndLanguageCode(UUID userId, String languageCode) {
        return languages.findByUserIdAndLanguageCode(userId, languageCode);
    }

    public long countByUserId(UUID userId) {
        return languages.countByUserId(userId);
    }

    public int deleteByUserIdAndLanguageCode(UUID userId, String languageCode) {
        return languages.deleteByUserIdAndLanguageCode(userId, languageCode);
    }

    public UserLanguage save(UserLanguage entity) {
        return languages.save(entity);
    }

    public UserLanguage update(UserLanguage entity) {
        return languages.update(entity);
    }

    public void saveAvatar(UUID userId, String contentType, byte[] image, long version) {
        avatars.upsert(userId, contentType, image, version);
    }

    public Optional<UserAvatar> findAvatar(UUID id) {
        return avatars.findById(id);
    }

    public void deleteAvatar(UUID id) {
        avatars.deleteById(id);
    }

    public Map<UUID, User> getCachedProfiles(Collection<UUID> userIds) {
        return cache.findAll(userIds);
    }

    public void cacheProfiles(Collection<User> users) {
        cache.putAll(users);
    }
}
