package com.sadafm.userservice.profile.repository;

import com.sadafm.userservice.profile.domain.UserLanguage;
import io.micronaut.data.jdbc.annotation.JdbcRepository;
import io.micronaut.data.model.query.builder.sql.Dialect;
import io.micronaut.data.repository.CrudRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@JdbcRepository(dialect = Dialect.POSTGRES)
interface UserLanguageRepository extends CrudRepository<UserLanguage, UUID> {

    List<UserLanguage> findByUserIdOrderByLanguageCode(UUID userId);

    Optional<UserLanguage> findByUserIdAndLanguageCode(UUID userId, String languageCode);

    long countByUserId(UUID userId);

    int deleteByUserIdAndLanguageCode(UUID userId, String languageCode);
}
