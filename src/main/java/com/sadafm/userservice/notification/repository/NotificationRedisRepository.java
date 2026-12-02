package com.sadafm.userservice.notification.repository;

import com.sadafm.userservice.notification.config.NotificationProperties;
import com.sadafm.userservice.shared.redis.RedisRepository;
import io.lettuce.core.RedisCommandExecutionException;
import io.lettuce.core.RedisFuture;
import io.lettuce.core.RedisNoScriptException;
import io.lettuce.core.ScriptOutputType;
import io.lettuce.core.SetArgs;
import io.lettuce.core.api.StatefulRedisConnection;
import io.lettuce.core.api.async.RedisAsyncCommands;
import io.micronaut.core.io.ResourceResolver;
import jakarta.inject.Singleton;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.Collection;
import java.util.HexFormat;
import java.util.OptionalLong;
import java.util.UUID;

/**
 * Minimal Upstash Redis operations for notifications:
 * <ul>
 *   <li>{@code notif:dedup:{key}} — burst/spam deduplication via {@code SET NX EX}</li>
 *   <li>{@code notif:unread:{userId}} — cached unread badge count incremented in one Lua trip when present</li>
 * </ul>
 */
@Singleton
class NotificationRedisRepository extends RedisRepository {

    private static final String DEDUP_PREFIX = "notif:dedup:";
    private static final String UNREAD_PREFIX = "notif:unread:";

    /** Decrements cached unread count only when the key exists and is positive, preserving its TTL. */
    private static final String DECR_IF_POSITIVE = """
            local current = redis.call('GET', KEYS[1])
            if not current then
                return -1
            end
            local num = tonumber(current)
            if not num or num <= 0 then
                redis.call('SET', KEYS[1], '0', 'EX', ARGV[1])
                return 0
            end
            local next = num - 1
            redis.call('SET', KEYS[1], tostring(next), 'EX', ARGV[1])
            return next
            """;

    private final long unreadTtlSeconds;
    private final String incrExistingUnreadSource;
    private final String incrExistingUnreadSha1;

    public NotificationRedisRepository(
            StatefulRedisConnection<String, String> connection,
            ResourceResolver resources,
            NotificationProperties properties) {
        super(connection);
        this.unreadTtlSeconds = Math.max(60, properties.unreadCacheTtl().toSeconds());
        this.incrExistingUnreadSource = loadResource(resources, "classpath:lua/incr_existing_unread.lua");
        this.incrExistingUnreadSha1 = sha1Hex(this.incrExistingUnreadSource);
    }

    /** Atomically claims a deduplication window. Returns {@code true} if fresh, {@code false} if duplicate. */
    public boolean tryClaimDedup(String key, Duration ttl) {
        long seconds = Math.max(1, ttl.toSeconds());
        RedisFuture<String> reply = connection.async()
                .set(DEDUP_PREFIX + key, "1", SetArgs.Builder.nx().ex(seconds));
        await(reply);
        return "OK".equals(reply.toCompletableFuture().join());
    }

    /** Clears an existing deduplication key (for example after an unfollow so a later re-follow notifies again). */
    public void clearDedup(String key) {
        if (key == null || key.isBlank()) {
            return;
        }
        await(connection.async().del(DEDUP_PREFIX + key));
    }

    public OptionalLong getUnreadCount(UUID userId) {
        RedisFuture<String> rawFuture = connection.async().get(unreadKey(userId));
        await(rawFuture);
        String raw = rawFuture.toCompletableFuture().join();
        if (raw == null) {
            return OptionalLong.empty();
        }
        try {
            return OptionalLong.of(Math.max(0L, Long.parseLong(raw)));
        } catch (NumberFormatException _) {
            return OptionalLong.empty();
        }
    }

    public void setUnreadCount(UUID userId, long count) {
        RedisFuture<String> reply = connection.async()
                .setex(unreadKey(userId), unreadTtlSeconds, Long.toString(Math.max(0L, count)));
        await(reply);
    }

    public void decrementUnreadIfPresent(UUID userId) {
        RedisFuture<Long> reply = connection.async().eval(
                DECR_IF_POSITIVE,
                ScriptOutputType.INTEGER,
                new String[]{unreadKey(userId)},
                Long.toString(unreadTtlSeconds));
        await(reply);
    }

    /** Increments all existing {@code notif:unread:{userId}} keys in a single Redis Lua script call. */
    public void incrementExistingUnreadBatch(Collection<UUID> recipientIds) {
        if (recipientIds.isEmpty()) {
            return;
        }
        String[] keys = recipientIds.stream()
                .distinct()
                .map(NotificationRedisRepository::unreadKey)
                .toArray(String[]::new);
        RedisAsyncCommands<String, String> async = connection.async();
        String ttlArg = Long.toString(unreadTtlSeconds);
        try {
            await(async.evalsha(incrExistingUnreadSha1, ScriptOutputType.INTEGER, keys, ttlArg));
        } catch (RedisCommandExecutionException e) {
            if (!(e instanceof RedisNoScriptException)
                    && (e.getMessage() == null || !e.getMessage().contains("NOSCRIPT"))) {
                throw e;
            }
            await(async.eval(incrExistingUnreadSource, ScriptOutputType.INTEGER, keys, ttlArg));
        }
    }

    public static String unreadKey(UUID userId) {
        return UNREAD_PREFIX + userId;
    }

    private static String loadResource(ResourceResolver resources, String path) {
        try (var in = resources.getResourceAsStream(path)
                .orElseThrow(() -> new IllegalStateException("Missing classpath resource " + path))) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String sha1Hex(String source) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-1").digest(source.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
