CREATE TABLE user_service.user_preferences (
    user_id UUID PRIMARY KEY REFERENCES user_service.users (id) ON DELETE CASCADE,
    schema_version SMALLINT NOT NULL DEFAULT 1,
    preferences JSONB NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
