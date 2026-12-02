CREATE VIEW user_service.social_block_pairs AS
SELECT blocker_id, blocked_id FROM user_service.blocks;

CREATE VIEW user_service.social_follow_pairs AS
SELECT follower_id, following_id FROM user_service.follows;
