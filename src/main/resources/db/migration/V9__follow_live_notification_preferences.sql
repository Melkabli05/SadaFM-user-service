ALTER TABLE user_service.follows
    ADD COLUMN live_notifications_muted BOOLEAN NOT NULL DEFAULT FALSE;

CREATE INDEX idx_follows_live_notification_target
    ON user_service.follows (following_id, follower_id)
    WHERE NOT live_notifications_muted;

CREATE OR REPLACE VIEW user_service.social_follow_pairs AS
SELECT follower_id, following_id, live_notifications_muted FROM user_service.follows;
