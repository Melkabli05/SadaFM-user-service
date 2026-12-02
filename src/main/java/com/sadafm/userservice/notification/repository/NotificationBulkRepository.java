package com.sadafm.userservice.notification.repository;

import com.sadafm.userservice.notification.domain.NotificationType;
import io.micronaut.core.annotation.Nullable;
import io.micronaut.data.jdbc.runtime.JdbcOperations;
import io.micronaut.transaction.annotation.Transactional;
import jakarta.inject.Singleton;
import lombok.RequiredArgsConstructor;

import java.sql.Array;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Single-statement bulk insert using PostgreSQL {@code unnest(?::uuid[]) ... RETURNING id, recipient_id}
 * so a 500-follower fan-out holds a Hikari connection for only a few milliseconds.
 */
@Singleton
@RequiredArgsConstructor
class NotificationBulkRepository {

    private static final String BULK_INSERT_SQL = """
            INSERT INTO notifications_schema.notifications (
                id, recipient_id, actor_id, actor_name, actor_avatar, type, reference_id, title, body, is_read, created_at
            )
            SELECT gen_random_uuid(), recipient_id, ?, ?, ?, ?, ?, ?, ?, FALSE, ?
            FROM unnest(?::uuid[]) AS t(recipient_id)
            RETURNING id, recipient_id
            """;

    private final JdbcOperations jdbc;

    @Transactional
    public Map<UUID, UUID> insertBatch(
            List<UUID> recipientIds,
            UUID actorId,
            @Nullable String actorName,
            @Nullable String actorAvatar,
            NotificationType type,
            @Nullable UUID referenceId,
            @Nullable String title,
            @Nullable String body,
            Instant createdAt) {
        if (recipientIds.isEmpty()) {
            return Map.of();
        }
        return jdbc.execute(connection -> {
            UUID[] recipientArray = recipientIds.toArray(UUID[]::new);
            Array pgArray = connection.createArrayOf("uuid", recipientArray);
            try (PreparedStatement ps = connection.prepareStatement(BULK_INSERT_SQL)) {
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

                Map<UUID, UUID> insertedByRecipient = new LinkedHashMap<>(recipientIds.size());
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        UUID notificationId = rs.getObject(1, UUID.class);
                        UUID recipientId = rs.getObject(2, UUID.class);
                        insertedByRecipient.put(recipientId, notificationId);
                    }
                }
                return insertedByRecipient;
            } finally {
                pgArray.free();
            }
        });
    }

    private static void setNullableString(PreparedStatement ps, int index, @Nullable String value) throws java.sql.SQLException {
        if (value != null) {
            ps.setString(index, value);
        } else {
            ps.setNull(index, Types.VARCHAR);
        }
    }
}
