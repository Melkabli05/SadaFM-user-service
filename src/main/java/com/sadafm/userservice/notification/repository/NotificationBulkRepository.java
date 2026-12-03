package com.sadafm.userservice.notification.repository;

import com.sadafm.userservice.notification.domain.NotificationDeduplication;
import com.sadafm.userservice.notification.domain.NotificationType;
import io.micronaut.core.annotation.Nullable;
import io.micronaut.data.jdbc.runtime.JdbcOperations;
import io.micronaut.transaction.annotation.Transactional;
import jakarta.inject.Singleton;
import lombok.RequiredArgsConstructor;

import java.sql.Array;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Singleton
@RequiredArgsConstructor
class NotificationBulkRepository {

    private static final String BULK_INSERT_SQL = """
            INSERT INTO notifications_schema.notifications (
                id, recipient_id, actor_id, actor_name, actor_avatar, type, reference_id, title, body, is_read, created_at
            )
            SELECT gen_random_uuid(), recipient_id, ?, ?, ?, ?, ?, ?, ?, FALSE, ?
            FROM unnest(?::uuid[]) AS t(recipient_id)
            """;

    private static final String HOST_LIVE_MUTE_FILTER = """
            WHERE NOT EXISTS (
                SELECT 1 FROM user_service.social_follow_pairs f
                WHERE f.follower_id = t.recipient_id AND f.following_id = ?
                  AND f.live_notifications_muted
            )
            """;

    private static final String RETURNING_INSERTED = "RETURNING id, recipient_id";

    private static final String CLAIM_SQL = """
            INSERT INTO notifications_schema.dispatch_claims (dedup_key, expires_at)
            SELECT dedup_key, ? FROM unnest(?::text[]) AS t(dedup_key) ORDER BY dedup_key
            ON CONFLICT (dedup_key) DO UPDATE SET expires_at = EXCLUDED.expires_at
            WHERE dispatch_claims.expires_at <= ?
            RETURNING dedup_key
            """;

    private final JdbcOperations jdbc;

    @Transactional
    public NotificationStore.BatchInsertResult insertBatch(
            List<UUID> recipientIds,
            UUID actorId,
            @Nullable String actorName,
            @Nullable String actorAvatar,
            NotificationType type,
            @Nullable UUID referenceId,
            @Nullable String title,
            @Nullable String body,
            Instant createdAt,
            @Nullable Duration dedupTtl) {
        if (recipientIds.isEmpty()) {
            return new NotificationStore.BatchInsertResult(Map.of(), false);
        }
        return jdbc.execute(connection -> {
            List<UUID> eligible = dedupTtl == null ? recipientIds
                    : claimRecipients(connection, recipientIds, actorId, type, referenceId, createdAt, dedupTtl);
            if (eligible.isEmpty()) {
                return new NotificationStore.BatchInsertResult(Map.of(), true);
            }
            boolean hostLive = type == NotificationType.HOST_WENT_LIVE;
            String sql = BULK_INSERT_SQL + (hostLive ? HOST_LIVE_MUTE_FILTER : "") + RETURNING_INSERTED;
            UUID[] recipientArray = eligible.toArray(UUID[]::new);
            Array pgArray = connection.createArrayOf("uuid", recipientArray);
            try (PreparedStatement ps = connection.prepareStatement(sql)) {
                ps.setObject(1, actorId);
                setNullableString(ps, 2, actorName);
                setNullableString(ps, 3, actorAvatar);
                ps.setString(4, type.name());
                if (referenceId != null) {
                    ps.setObject(5, referenceId);
                } else {
                    ps.setNull(5, Types.OTHER);
                }
                setNullableString(ps, 6, title);
                setNullableString(ps, 7, body);
                ps.setTimestamp(8, Timestamp.from(createdAt));
                ps.setArray(9, pgArray);
                if (hostLive) {
                    ps.setObject(10, actorId);
                }

                Map<UUID, UUID> insertedByRecipient = new LinkedHashMap<>(eligible.size());
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        UUID notificationId = rs.getObject(1, UUID.class);
                        UUID recipientId = rs.getObject(2, UUID.class);
                        insertedByRecipient.put(recipientId, notificationId);
                    }
                }
                if (insertedByRecipient.isEmpty() && hostLive && dedupTtl != null) {
                    try (PreparedStatement release = connection.prepareStatement(
                            "DELETE FROM notifications_schema.dispatch_claims WHERE dedup_key = ?")) {
                        release.setString(1, NotificationDeduplication.buildDedupKey(type, actorId, referenceId, null));
                        release.executeUpdate();
                    }
                }
                return new NotificationStore.BatchInsertResult(insertedByRecipient, false);
            } finally {
                pgArray.free();
            }
        });
    }

    private static List<UUID> claimRecipients(Connection connection, List<UUID> recipients, UUID actorId,
                                              NotificationType type, @Nullable UUID referenceId,
                                              Instant now, Duration ttl) throws SQLException {
        if (type == NotificationType.HOST_WENT_LIVE) {
            String key = NotificationDeduplication.buildDedupKey(type, actorId, referenceId, null);
            return claim(connection, List.of(key), now, ttl).isEmpty() ? List.of() : recipients;
        }
        Map<String, UUID> byKey = new LinkedHashMap<>();
        for (UUID recipient : recipients) {
            byKey.put(NotificationDeduplication.buildDedupKey(type, actorId, referenceId, recipient), recipient);
        }
        var keys = List.copyOf(byKey.keySet());
        return claim(connection, keys, now, ttl).stream().map(byKey::get).toList();
    }

    private static Set<String> claim(Connection connection, List<String> keys, Instant now, Duration ttl) throws SQLException {
        Array array = connection.createArrayOf("text", keys.toArray(String[]::new));
        try (PreparedStatement statement = connection.prepareStatement(CLAIM_SQL)) {
            statement.setTimestamp(1, Timestamp.from(now.plus(ttl)));
            statement.setArray(2, array);
            statement.setTimestamp(3, Timestamp.from(now));
            Set<String> claimed = new HashSet<>();
            try (ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    claimed.add(result.getString(1));
                }
            }
            return claimed;
        } finally {
            array.free();
        }
    }

    private static void setNullableString(PreparedStatement ps, int index, @Nullable String value) throws java.sql.SQLException {
        if (value != null) {
            ps.setString(index, value);
        } else {
            ps.setNull(index, Types.VARCHAR);
        }
    }
}
