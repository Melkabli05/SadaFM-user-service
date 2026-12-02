package com.sadafm.userservice.notification.service.impl;

import com.sadafm.userservice.notification.dto.NotificationResponse;
import com.sadafm.userservice.notification.service.NotificationService;
import com.sadafm.userservice.notification.service.NotificationStreamRegistry;
import io.micronaut.http.sse.Event;
import jakarta.inject.Singleton;
import reactor.core.publisher.Sinks;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

@Singleton
class InMemoryNotificationStreamRegistryImpl implements NotificationStreamRegistry {

    private static final int SINK_BUFFER_SIZE = 64;

    private final ConcurrentHashMap<UUID, Set<Sinks.Many<Event<NotificationResponse>>>> streams = new ConcurrentHashMap<>();

    @Override
    public Sinks.Many<Event<NotificationResponse>> register(UUID userId) {
        Sinks.Many<Event<NotificationResponse>> sink = Sinks.many().multicast().onBackpressureBuffer(SINK_BUFFER_SIZE, false);
        streams.computeIfAbsent(userId, _ -> ConcurrentHashMap.newKeySet()).add(sink);
        return sink;
    }

    @Override
    public void unregister(UUID userId, Sinks.Many<Event<NotificationResponse>> sink) {
        streams.computeIfPresent(userId, (_, set) -> {
            set.remove(sink);
            return set.isEmpty() ? null : set;
        });
        sink.tryEmitComplete();
    }

    @Override
    public boolean isOnline(UUID userId) {
        Set<Sinks.Many<Event<NotificationResponse>>> userSinks = streams.get(userId);
        return userSinks != null && !userSinks.isEmpty();
    }

    @Override
    public void emit(UUID userId, NotificationResponse notification) {
        Set<Sinks.Many<Event<NotificationResponse>>> userSinks = streams.get(userId);
        if (userSinks == null || userSinks.isEmpty()) {
            return;
        }
        Event<NotificationResponse> event = Event.of(notification)
                .name("notification")
                .id(NotificationService.formatSseEventId(notification));
        for (Sinks.Many<Event<NotificationResponse>> sink : userSinks) {
            Sinks.EmitResult result = sink.tryEmitNext(event);
            if (result.isFailure() && (result == Sinks.EmitResult.FAIL_TERMINATED || result == Sinks.EmitResult.FAIL_CANCELLED)) {
                unregister(userId, sink);
            }
        }
    }
}
