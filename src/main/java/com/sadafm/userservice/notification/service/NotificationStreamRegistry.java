package com.sadafm.userservice.notification.service;

import com.sadafm.userservice.notification.dto.NotificationResponse;
import io.micronaut.http.sse.Event;
import reactor.core.publisher.Sinks;

import java.util.UUID;

/**
 * Tracks active in-memory SSE streams for connected users.
 * Swappable to a Redis Pub/Sub-backed implementation if horizontally scaled beyond a single node.
 */
public interface NotificationStreamRegistry {

    Sinks.Many<Event<NotificationResponse>> register(UUID userId);

    /** Non-blocking in-memory cleanup safe to call from Reactor {@code doFinally} on Netty event-loop threads. */
    void unregister(UUID userId, Sinks.Many<Event<NotificationResponse>> sink);

    boolean isOnline(UUID userId);

    void emit(UUID userId, NotificationResponse notification);
}
