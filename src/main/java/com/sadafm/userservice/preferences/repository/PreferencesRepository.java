package com.sadafm.userservice.preferences.repository;

import io.micronaut.data.annotation.Query;
import io.micronaut.data.jdbc.annotation.JdbcRepository;
import io.micronaut.data.model.query.builder.sql.Dialect;
import io.micronaut.data.repository.CrudRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@JdbcRepository(dialect = Dialect.POSTGRES)
interface PreferencesRepository extends CrudRepository<PreferencesRow, UUID> {
    @Query("SELECT id FROM user_service.users WHERE id = :userId FOR NO KEY UPDATE")
    Optional<UUID> lockOwner(UUID userId);

    @Query(value = """
            SELECT candidate.id
            FROM unnest(CAST(:users AS uuid[])) AS candidate(id)
            LEFT JOIN user_service.user_preferences p ON p.user_id = candidate.id
            WHERE COALESCE(CAST(p.preferences->'privacy'->>'showOnlineStatus' AS boolean), TRUE)
            """, nativeQuery = true)
    List<UUID> visibleUsers(String users);

    String NOTIFICATION_ELIGIBILITY = """
            LEFT JOIN user_service.user_preferences p ON p.user_id = candidate.id
            CROSS JOIN LATERAL (
                SELECT p.preferences->'notifications'->'quietHours' AS quiet,
                       p.preferences->'privacy'->>'allowRoomInvites' AS invites
            ) settings
            CROSS JOIN LATERAL (
                SELECT CAST(timezone(settings.quiet->>'timezone', CURRENT_TIMESTAMP) AS time) AS local_time,
                       CAST(settings.quiet->>'start' AS time) AS starts,
                       CAST(settings.quiet->>'end' AS time) AS ends
            ) hours
            WHERE COALESCE(CAST(p.preferences->'notifications'->>CAST(:flag AS text) AS boolean), TRUE)
              AND NOT COALESCE(CASE WHEN hours.starts <= hours.ends
                                     THEN hours.local_time >= hours.starts AND hours.local_time < hours.ends
                                     ELSE hours.local_time >= hours.starts OR hours.local_time < hours.ends END, FALSE)
            """;

    @Query(value = """
            SELECT candidate.id
            FROM user_service.social_follow_pairs f
            CROSS JOIN LATERAL (SELECT f.follower_id AS id) candidate
            """ + NOTIFICATION_ELIGIBILITY + """
              AND f.following_id = :actorId
              AND NOT f.live_notifications_muted
              AND candidate.id <> :actorId
              AND NOT EXISTS (
                  SELECT 1 FROM user_service.social_block_pairs b
                  WHERE (b.blocker_id = :actorId AND b.blocked_id = candidate.id)
                     OR (b.blocker_id = candidate.id AND b.blocked_id = :actorId)
              )
            """, nativeQuery = true)
    List<UUID> hostLiveRecipients(UUID actorId, String flag);

    @Query(value = """
            SELECT candidate.id
            FROM unnest(CAST(:recipients AS uuid[])) WITH ORDINALITY AS candidate(id, position)
            """ + NOTIFICATION_ELIGIBILITY + """
              AND (NOT :invite OR CASE settings.invites
                  WHEN 'NOBODY' THEN FALSE
                  WHEN 'FOLLOWING' THEN EXISTS (
                      SELECT 1 FROM user_service.social_follow_pairs f
                      WHERE f.follower_id = candidate.id AND f.following_id = :actorId
                  )
                  ELSE TRUE END)
              AND (:flag <> 'hostWentLive' OR NOT EXISTS (
                  SELECT 1 FROM user_service.social_follow_pairs f
                  WHERE f.follower_id = candidate.id AND f.following_id = :actorId
                    AND f.live_notifications_muted
              ))
            ORDER BY candidate.position
            """, nativeQuery = true)
    List<UUID> allowedRecipients(String recipients, String flag, boolean invite, UUID actorId);
}
