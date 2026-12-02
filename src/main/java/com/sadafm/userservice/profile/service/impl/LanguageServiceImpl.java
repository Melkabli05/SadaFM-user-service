package com.sadafm.userservice.profile.service.impl;

import com.sadafm.userservice.profile.domain.DiscoveredUser;
import com.sadafm.userservice.profile.domain.LanguageType;
import com.sadafm.userservice.profile.domain.User;
import com.sadafm.userservice.profile.domain.UserLanguage;
import com.sadafm.userservice.profile.dto.AddLanguageRequest;
import com.sadafm.userservice.profile.dto.ApiMapper;
import com.sadafm.userservice.profile.dto.LanguageMatrixResponse;
import com.sadafm.userservice.profile.dto.UserPageResponse;
import com.sadafm.userservice.profile.repository.ProfileStore;
import com.sadafm.userservice.profile.service.LanguageService;
import com.sadafm.userservice.profile.service.UserService;
import com.sadafm.userservice.shared.config.ProblemType;
import com.sadafm.userservice.shared.config.UserProperties;
import io.micronaut.core.annotation.Nullable;
import io.micronaut.transaction.annotation.Transactional;
import jakarta.inject.Singleton;
import lombok.RequiredArgsConstructor;

import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@Singleton
@RequiredArgsConstructor
class LanguageServiceImpl implements LanguageService {

    private final UserService userService;
    private final ProfileStore store;
    private final ApiMapper mapper;
    private final UserProperties properties;

    @Override
    public LanguageMatrixResponse getLanguages(UUID userId) {
        userService.getRequiredUser(userId);
        return matrix(userId);
    }

    @Override
    @Transactional
    public LanguageMatrixResponse addLanguage(UUID userId, AddLanguageRequest request) {
        User user = lockProfile(userId);
        Optional<UserLanguage> existing = store.findByUserIdAndLanguageCode(userId, request.languageCode());
        if (existing.isPresent()) {
            UserLanguage row = existing.get();
            if (row.languageType() != request.languageType()) {
                if (row.isNative() && row.languageCode().equals(user.nativeLanguage())) {
                    throw ProblemType.PRIMARY_LANGUAGE_REQUIRED.because(
                            "'" + request.languageCode() + "' is your primary native language: change it on your profile first");
                }
                UserLanguage switched = request.languageType() == LanguageType.NATIVE
                        ? row.asNative()
                        : row.asLearning(request.proficiencyLevel());
                store.update(switched);
            } else if (!row.isNative()) {
                store.update(row.withProficiency(request.proficiencyLevel()));
            }
        } else {
            if (store.countByUserId(userId) >= properties.maxLanguages()) {
                throw ProblemType.TOO_MANY_LANGUAGES.because("You can list at most " + properties.maxLanguages() + " languages");
            }
            store.save(request.languageType() == LanguageType.NATIVE
                    ? UserLanguage.nativeOf(userId, request.languageCode())
                    : UserLanguage.learning(userId, request.languageCode(), request.proficiencyLevel()));
        }
        return matrix(userId);
    }

    @Override
    @Transactional
    public LanguageMatrixResponse removeLanguage(UUID userId, String languageCode) {
        User user = lockProfile(userId);
        UserLanguage row = store.findByUserIdAndLanguageCode(userId, languageCode)
                .orElseThrow(() -> ProblemType.LANGUAGE_NOT_FOUND.because("You do not list '" + languageCode + "'"));
        if (row.isNative() && row.languageCode().equals(user.nativeLanguage())) {
            throw ProblemType.PRIMARY_LANGUAGE_REQUIRED.because("'" + languageCode + "' is your primary native language: change it on your profile first");
        }
        store.deleteByUserIdAndLanguageCode(userId, languageCode);
        return matrix(userId);
    }

    @Override
    public UserPageResponse findPartners(UUID viewerId, @Nullable String nativeLang, @Nullable String learningLang, int size,
                                         @Nullable Instant afterCreatedAt, @Nullable UUID afterId) {
        User viewer = userService.getRequiredUser(viewerId);
        // What the person speaks and what they are learning, all of it: a partner may match on any of them. Naming a language in the
        // request replaces that side with just that language.
        List<UserLanguage> mine = blankToNull(nativeLang) == null || blankToNull(learningLang) == null
                ? store.findByUserIdOrderByLanguageCode(viewerId) : List.of();
        Set<String> speaks = new LinkedHashSet<>();
        Set<String> learns = new LinkedHashSet<>();
        if (blankToNull(nativeLang) == null) {
            speaks.add(viewer.nativeLanguage());
            mine.stream().filter(UserLanguage::isNative).map(UserLanguage::languageCode).forEach(speaks::add);
        } else {
            speaks.add(nativeLang);
        }
        if (blankToNull(learningLang) == null) {
            mine.stream().filter(language -> !language.isNative()).map(UserLanguage::languageCode).forEach(learns::add);
            if (learns.isEmpty()) {
                throw ProblemType.NO_LEARNING_LANGUAGE.because("Add a language you are learning, or say which one to match with (learningLang)");
            }
        } else {
            learns.add(learningLang);
        }

        // One extra row tells whether another page exists, without a COUNT.
        int limit = size + 1;
        List<DiscoveredUser> rows = afterCreatedAt == null || afterId == null
                ? store.findMatches(viewerId, learns, speaks, limit)
                : store.findMatchesAfter(viewerId, learns, speaks, afterCreatedAt, afterId, limit);
        boolean hasNext = rows.size() > size;
        List<DiscoveredUser> page = hasNext ? rows.subList(0, size) : rows;
        DiscoveredUser last = page.isEmpty() ? null : page.getLast();
        return new UserPageResponse(mapper.toDiscoveries(page), hasNext,
                hasNext ? last.createdAt() : null, hasNext ? last.id() : null);
    }

    private LanguageMatrixResponse matrix(UUID userId) {
        return mapper.toMatrix(userId, store.findByUserIdOrderByLanguageCode(userId));
    }

    private User lockProfile(UUID userId) {
        return store.findByIdForUpdate(userId)
                .orElseThrow(() -> ProblemType.USER_NOT_FOUND.because("User " + userId + " does not exist"));
    }

    @Nullable
    private static String blankToNull(@Nullable String value) {
        return value == null || value.isBlank() ? null : value;
    }
}
