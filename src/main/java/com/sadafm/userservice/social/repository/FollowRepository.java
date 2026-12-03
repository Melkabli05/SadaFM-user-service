package com.sadafm.userservice.social.repository;

import com.sadafm.userservice.social.domain.FollowEdge;
import io.micronaut.data.annotation.Query;
import io.micronaut.data.jdbc.annotation.JdbcRepository;
import io.micronaut.data.model.query.builder.sql.Dialect;
import io.micronaut.data.repository.GenericRepository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * The follow graph in PostgreSQL, which is its source of truth. The {@code follows} table has a composite key, so it is written with
 * plain SQL rather than mapped as an entity.
 */
@JdbcRepository(dialect = Dialect.POSTGRES)
interface FollowRepository extends GenericRepository<FollowRow, UUID> {

    @Query("SELECT live_notifications_muted FROM user_service.follows WHERE follower_id = :followerId AND following_id = :targetId")
    Optional<Boolean> liveNotificationsMuted(UUID followerId, UUID targetId);

    @Query("UPDATE user_service.follows SET live_notifications_muted = :muted WHERE follower_id = :followerId AND following_id = :targetId")
    int updateLiveNotificationsMuted(UUID followerId, UUID targetId, boolean muted);

    /** @return 1 if the follow was made, 0 if it already existed */
    @Query(value = """
            INSERT INTO user_service.follows (follower_id, following_id, created_at)
            VALUES (:followerId, :followingId, :createdAt)
            ON CONFLICT DO NOTHING
            """, nativeQuery = true)
    int follow(UUID followerId, UUID followingId, Instant createdAt);

    @Query(value = "DELETE FROM user_service.follows WHERE follower_id = :followerId AND following_id = :followingId", nativeQuery = true)
    int unfollow(UUID followerId, UUID followingId);

    @Query(value = """
            SELECT EXISTS(
                SELECT 1 FROM user_service.follows
                WHERE follower_id = :followerId AND following_id = :followingId
            )
            """, nativeQuery = true)
    boolean existsFollow(UUID followerId, UUID followingId);

    /** Removes the follows between two users in both directions: what a block does. */
    @Query(value = """
            DELETE FROM user_service.follows
            WHERE (follower_id = :a AND following_id = :b) OR (follower_id = :b AND following_id = :a)
            """, nativeQuery = true)
    int deleteBetween(UUID a, UUID b);

    /** Everyone who follows the user or is followed by them: whose follower and following counts a deletion changes. */
    @Query(value = """
            SELECT following_id FROM user_service.follows WHERE follower_id = :userId
            UNION
            SELECT follower_id FROM user_service.follows WHERE following_id = :userId
            """, nativeQuery = true)
    List<UUID> findNeighbours(UUID userId);

    /** A chunk of the accounts the user follows, newest first, strictly after the given position. */
    @Query(value = """
            SELECT following_id AS user_id, created_at FROM user_service.follows
            WHERE follower_id = :userId AND (created_at, following_id) < (:afterCreatedAt, :afterId)
            ORDER BY created_at DESC, following_id DESC
            LIMIT :limit
            """, nativeQuery = true)
    List<FollowEdge> findFollowingAfter(UUID userId, Instant afterCreatedAt, UUID afterId, int limit);

    /** A chunk of the user's followers, newest first, strictly after the given position. */
    @Query(value = """
            SELECT follower_id AS user_id, created_at FROM user_service.follows
            WHERE following_id = :userId AND (created_at, follower_id) < (:afterCreatedAt, :afterId)
            ORDER BY created_at DESC, follower_id DESC
            LIMIT :limit
            """, nativeQuery = true)
    List<FollowEdge> findFollowersAfter(UUID userId, Instant afterCreatedAt, UUID afterId, int limit);
}
