-- Isolated schema for notifications and Web Push subscriptions.
CREATE SCHEMA IF NOT EXISTS notifications_schema;

CREATE TABLE notifications_schema.notifications (
    id            UUID         PRIMARY KEY,
    recipient_id  UUID         NOT NULL,
    actor_id      UUID         NOT NULL,
    actor_name    VARCHAR(100),
    actor_avatar  VARCHAR(256),
    type          VARCHAR(40)  NOT NULL,
    reference_id  UUID,
    title         VARCHAR(120),
    body          VARCHAR(280),
    is_read       BOOLEAN      NOT NULL DEFAULT FALSE,
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

-- Aligns with Micronaut Data CursoredPageable (recipient_id, created_at DESC, id DESC).
CREATE INDEX idx_notifications_recipient_cursor
    ON notifications_schema.notifications (recipient_id, created_at DESC, id DESC);

-- Partial index makes unread count fallback queries near-instant.
CREATE INDEX idx_notifications_recipient_unread
    ON notifications_schema.notifications (recipient_id)
    WHERE is_read = FALSE;

CREATE TABLE notifications_schema.push_subscriptions (
    id          UUID          PRIMARY KEY,
    user_id     UUID          NOT NULL,
    endpoint    TEXT          NOT NULL UNIQUE,
    p256dh_key  VARCHAR(256)  NOT NULL,
    auth_secret VARCHAR(128)  NOT NULL,
    platform    VARCHAR(24),
    created_at  TIMESTAMPTZ   NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_push_subscriptions_user
    ON notifications_schema.push_subscriptions (user_id);
