package com.sadafm.userservice.notification.repository;

import com.sadafm.userservice.notification.domain.Notification;
import com.sadafm.userservice.notification.domain.NotificationType;
import io.micronaut.data.annotation.Query;
import io.micronaut.data.jdbc.annotation.JdbcRepository;
import io.micronaut.data.model.CursoredPage;
import io.micronaut.data.model.CursoredPageable;
import io.micronaut.data.model.query.builder.sql.Dialect;
import io.micronaut.data.repository.CrudRepository;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Persistent user notifications stored in {@code notifications_schema.notifications}. */
@JdbcRepository(dialect = Dialect.POSTGRES)
interface NotificationRepository extends CrudRepository<Notification, UUID> {

    CursoredPage<Notification> findByRecipientId(UUID recipientId, CursoredPageable pageable);

    Optional<Notification> findByIdAndRecipientId(UUID id, UUID recipientId);

    long countByRecipientIdAndReadFalse(UUID recipientId);

    @Query("""
            UPDATE notifications_schema.notifications
            SET is_read = TRUE
            WHERE id = :id AND recipient_id = :recipientId AND is_read = FALSE
            """)
    int markRead(UUID id, UUID recipientId);

    @Query("""
            UPDATE notifications_schema.notifications
            SET is_read = TRUE
            WHERE recipient_id = :recipientId AND is_read = FALSE
            """)
    int markAllRead(UUID recipientId);

    /** Replay missed notifications created strictly after the given anchor for SSE {@code Last-Event-ID} recovery. */
    @Query(value = """
            SELECT id, recipient_id, actor_id, actor_name, actor_avatar, type, reference_id, title, body, is_read, created_at
            FROM notifications_schema.notifications
            WHERE recipient_id = :recipientId
              AND (created_at, id) > (:afterCreatedAt, :afterId)
            ORDER BY created_at ASC, id ASC
            LIMIT :limit
            """, nativeQuery = true)
    List<Notification> findMissedAfter(UUID recipientId, Instant afterCreatedAt, UUID afterId, int limit);

    @Query("""
            DELETE FROM notifications_schema.notifications
            WHERE (is_read = TRUE AND created_at < :readBefore)
               OR (is_read = FALSE AND created_at < :unreadBefore)
            """)
    int deleteExpired(Instant readBefore, Instant unreadBefore);

    int deleteByIdAndRecipientId(UUID id, UUID recipientId);

    int deleteByRecipientId(UUID recipientId);

    int deleteByRecipientIdAndReadFalse(UUID recipientId);

    int deleteByRecipientIdAndTypeIn(UUID recipientId, Collection<NotificationType> types);
    @Query("DELETE FROM notifications_schema.dispatch_claims WHERE dedup_key = :key")
    void clearDispatchClaim(String key);

    @Query("DELETE FROM notifications_schema.dispatch_claims WHERE expires_at <= :now")
    void deleteExpiredDispatchClaims(Instant now);
}