package com.sadafm.userservice.profile.dto;

import com.sadafm.userservice.profile.domain.ProficiencyLevel;
import io.micronaut.serde.annotation.Serdeable;

/** A language being learned and how far along the learner is. */
@Serdeable.Serializable
public record LanguageEntryResponse(String languageCode, ProficiencyLevel proficiencyLevel) {
}
