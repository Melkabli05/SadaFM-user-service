package com.sadafm.userservice.preferences.web;

import com.sadafm.userservice.preferences.dto.UserPreferences;
import com.sadafm.userservice.preferences.service.UserPreferencesService;
import com.sadafm.userservice.shared.security.CurrentUser;
import io.micronaut.core.annotation.Nullable;
import io.micronaut.http.HttpHeaders;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.MutableHttpResponse;
import io.micronaut.http.annotation.Body;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Delete;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.annotation.Header;
import io.micronaut.http.annotation.Patch;
import io.micronaut.json.JsonMapper;
import io.micronaut.json.tree.JsonNode;
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.scheduling.annotation.ExecuteOn;
import io.micronaut.security.annotation.Secured;
import io.micronaut.security.rules.SecurityRule;
import lombok.RequiredArgsConstructor;

import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.UUID;

@Controller("/api/v1/users/me/preferences")
@Secured(SecurityRule.IS_AUTHENTICATED)
@ExecuteOn(TaskExecutors.BLOCKING)
@RequiredArgsConstructor
class UserPreferencesController {
    private final UserPreferencesService preferences;
    private final JsonMapper json;

    @Get
    HttpResponse<UserPreferences> get(@CurrentUser UUID userId,
                                      @Header(HttpHeaders.IF_NONE_MATCH) @Nullable String condition) throws IOException, NoSuchAlgorithmException {
        var value = preferences.get(userId);
        String tag = tag(value);
        boolean matched = condition != null && Arrays.stream(condition.split(","))
                .map(String::strip).anyMatch(candidate -> candidate.equals("*") || candidate.equals(tag) || candidate.equals("W/" + tag));
        return headers(matched ? HttpResponse.notModified() : HttpResponse.ok(value), tag);
    }

    @Patch(consumes = {"application/merge-patch+json", "application/json"})
    HttpResponse<UserPreferences> patch(@CurrentUser UUID userId, @Body JsonNode patch) throws IOException, NoSuchAlgorithmException {
        return response(preferences.patch(userId, patch));
    }

    @Delete
    HttpResponse<UserPreferences> reset(@CurrentUser UUID userId) throws IOException, NoSuchAlgorithmException {
        return response(preferences.reset(userId));
    }

    private HttpResponse<UserPreferences> response(UserPreferences value) throws IOException, NoSuchAlgorithmException {
        return headers(HttpResponse.ok(value), tag(value));
    }

    private String tag(UserPreferences value) throws IOException, NoSuchAlgorithmException {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(json.writeValueAsBytes(value));
        return '"' + HexFormat.of().formatHex(digest) + '"';
    }

    private static MutableHttpResponse<UserPreferences> headers(MutableHttpResponse<UserPreferences> response, String tag) {
        return response.header(HttpHeaders.ETAG, tag).header(HttpHeaders.CACHE_CONTROL, "private, no-cache")
                .header(HttpHeaders.VARY, HttpHeaders.AUTHORIZATION);
    }
}
