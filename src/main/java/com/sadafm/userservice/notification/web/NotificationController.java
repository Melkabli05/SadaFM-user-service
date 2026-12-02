package com.sadafm.userservice.notification.web;

import com.sadafm.userservice.notification.config.NotificationProperties;
import com.sadafm.userservice.notification.dto.DeletePushSubscriptionRequest;
import com.sadafm.userservice.notification.dto.NotificationResponse;
import com.sadafm.userservice.notification.dto.PushSubscriptionRequest;
import com.sadafm.userservice.notification.dto.UnreadCountResponse;
import com.sadafm.userservice.notification.service.NotificationService;
import com.sadafm.userservice.notification.service.NotificationStreamRegistry;
import com.sadafm.userservice.shared.config.ProblemType;
import com.sadafm.userservice.shared.config.UserConstants;
import com.sadafm.userservice.shared.security.CurrentUser;
import io.micronaut.core.annotation.Nullable;
import io.micronaut.data.model.CursoredPage;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.MediaType;
import io.micronaut.http.annotation.Body;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Delete;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.annotation.Header;
import io.micronaut.http.annotation.Patch;
import io.micronaut.http.annotation.Post;
import io.micronaut.http.annotation.QueryValue;
import io.micronaut.http.annotation.Status;
import io.micronaut.http.sse.Event;
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.scheduling.annotation.ExecuteOn;
import io.micronaut.security.annotation.Secured;
import io.micronaut.security.rules.SecurityRule;
import io.micronaut.validation.Validated;
import jakarta.inject.Named;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Sinks;
import reactor.core.scheduler.Scheduler;
import reactor.core.scheduler.Schedulers;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;

/** Authenticated user notification inbox, live SSE stream, and Web Push subscription endpoints. */
@Controller("/api/v1/notifications")
@Secured(SecurityRule.IS_AUTHENTICATED)
@Validated
@Slf4j
class NotificationController {

    private static final int SSE_BUFFER_LIMIT = 128;

    private final NotificationService notifications;
    private final NotificationStreamRegistry streamRegistry;
    private final NotificationProperties properties;
    private final Scheduler blockingScheduler;

    NotificationController(
            NotificationService notifications,
            NotificationStreamRegistry streamRegistry,
            NotificationProperties properties,
            @Named(TaskExecutors.BLOCKING) ExecutorService blockingExecutor) {
        this.notifications = notifications;
        this.streamRegistry = streamRegistry;
        this.properties = properties;
        this.blockingScheduler = Schedulers.fromExecutor(blockingExecutor);
    }

    @Get
    @ExecuteOn(TaskExecutors.BLOCKING)
    CursoredPage<NotificationResponse> list(
            @CurrentUser UUID userId,
            @QueryValue(defaultValue = "20") @Min(1) @Max(UserConstants.MAX_NOTIFICATIONS_PAGE_SIZE) int size,
            @Nullable @QueryValue Instant afterCreatedAt,
            @Nullable @QueryValue UUID afterId) {
        return notifications.listInbox(userId, size, afterCreatedAt, afterId);
    }

    @Get("/unread-count")
    @ExecuteOn(TaskExecutors.BLOCKING)
    UnreadCountResponse unreadCount(@CurrentUser UUID userId) {
        return new UnreadCountResponse(notifications.unreadCount(userId));
    }

    @Patch("/{id}/read")
    @Status(HttpStatus.NO_CONTENT)
    @ExecuteOn(TaskExecutors.BLOCKING)
    void markRead(@CurrentUser UUID userId, UUID id) {
        notifications.markRead(userId, id);
    }

    @Post("/mark-all-read")
    @Status(HttpStatus.NO_CONTENT)
    @ExecuteOn(TaskExecutors.BLOCKING)
    void markAllRead(@CurrentUser UUID userId) {
        notifications.markAllRead(userId);
    }

    @Delete("/{id}")
    @Status(HttpStatus.NO_CONTENT)
    @ExecuteOn(TaskExecutors.BLOCKING)
    void deleteNotification(@CurrentUser UUID userId, UUID id) {
        notifications.deleteNotification(userId, id);
    }

    @Delete
    @Status(HttpStatus.NO_CONTENT)
    @ExecuteOn(TaskExecutors.BLOCKING)
    void clearNotifications(@CurrentUser UUID userId, @Nullable @QueryValue String filter) {
        notifications.clearNotifications(userId, filter);
    }

    @Get(value = "/stream", produces = MediaType.TEXT_EVENT_STREAM)
    Flux<Event<?>> stream(@CurrentUser UUID userId, @Nullable @Header("Last-Event-ID") String lastEventId) {
        Flux<Event<NotificationResponse>> notificationsFlux = Flux.defer(() -> {
            Sinks.Many<Event<NotificationResponse>> sink = streamRegistry.register(userId);
            Set<UUID> replayedIds = ConcurrentHashMap.newKeySet();

            Flux<Event<NotificationResponse>> replayFlux = (lastEventId == null || lastEventId.isBlank())
                    ? Flux.empty()
                    : Flux.defer(() -> {
                                List<NotificationResponse> missed = notifications.replayMissed(userId, lastEventId);
                                missed.forEach(item -> replayedIds.add(item.id()));
                                return Flux.fromIterable(missed);
                            })
                            .subscribeOn(blockingScheduler)
                            .map(item -> Event.of(item)
                                    .name("notification")
                                    .id(NotificationService.formatSseEventId(item)))
                            .onErrorResume(e -> {
                                log.warn("Failed to replay missed notifications for user {}; continuing with live stream", userId, e);
                                return Flux.empty();
                            });

            Flux<Event<NotificationResponse>> liveFlux = sink.asFlux()
                    .filter(event -> event.getData() == null || !replayedIds.contains(event.getData().id()));

            // Critical Netty safety rule: doFinally only performs non-blocking ConcurrentHashMap cleanup.
            return replayFlux
                    .concatWith(liveFlux)
                    .doFinally(_ -> streamRegistry.unregister(userId, sink));
        });

        Flux<Event<?>> heartbeats = Flux.interval(properties.sseHeartbeatInterval())
                .map(_ -> Event.of("").comment("ping"));

        return Flux.merge(notificationsFlux, heartbeats).onBackpressureBuffer(SSE_BUFFER_LIMIT);
    }

    @Post("/push-subscriptions")
    @Status(HttpStatus.NO_CONTENT)
    @ExecuteOn(TaskExecutors.BLOCKING)
    void registerPushSubscription(@CurrentUser UUID userId, @Body @Valid PushSubscriptionRequest request) {
        notifications.registerPushSubscription(userId, request);
    }

    @Delete("/push-subscriptions")
    @Status(HttpStatus.NO_CONTENT)
    @ExecuteOn(TaskExecutors.BLOCKING)
    void removePushSubscription(
            @CurrentUser UUID userId,
            @Nullable @Body @Valid DeletePushSubscriptionRequest body,
            @Nullable @QueryValue String endpoint) {
        String targetEndpoint = body != null ? body.endpoint() : endpoint;
        if (targetEndpoint == null || targetEndpoint.isBlank()) {
            throw ProblemType.INVALID_INPUT.because("Subscription endpoint is required");
        }
        notifications.removePushSubscription(userId, targetEndpoint);
    }
}