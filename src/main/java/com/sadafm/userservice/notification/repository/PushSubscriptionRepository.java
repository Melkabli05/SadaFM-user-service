package com.sadafm.userservice.notification.repository;

import com.sadafm.userservice.notification.domain.PushSubscription;
import io.micronaut.core.annotation.Nullable;
import io.micronaut.data.annotation.Query;
import io.micronaut.data.jdbc.annotation.JdbcRepository;
import io.micronaut.data.model.query.builder.sql.Dialect;
import io.micronaut.data.repository.CrudRepository;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

/** Browser Web Push subscriptions stored in {@code notifications_schema.push_subscriptions}. */
@JdbcRepository(dialect = Dialect.POSTGRES)
interface PushSubscriptionRepository extends CrudRepository<PushSubscription, UUID> {

    @Query(value = """
            INSERT INTO notifications_schema.push_subscriptions (
                id, user_id, endpoint, p256dh_key, auth_secret, platform, created_at
            )
            VALUES (:id, :userId, :endpoint, :p256dhKey, :authSecret, :platform, :createdAt)
            ON CONFLICT (endpoint) DO UPDATE
            SET user_id = EXCLUDED.user_id,
                p256dh_key = EXCLUDED.p256dh_key,
                auth_secret = EXCLUDED.auth_secret,
                platform = EXCLUDED.platform,
                created_at = EXCLUDED.created_at
            """, nativeQuery = true)
    void upsert(UUID id, UUID userId, String endpoint, String p256dhKey, String authSecret,
                @Nullable String platform, Instant createdAt);

    int deleteByUserIdAndEndpoint(UUID userId, String endpoint);

    int deleteByEndpointIn(Collection<String> endpoints);

    int deleteByUserId(UUID userId);

    List<PushSubscription> findByUserIdIn(Collection<UUID> userIds);
}
