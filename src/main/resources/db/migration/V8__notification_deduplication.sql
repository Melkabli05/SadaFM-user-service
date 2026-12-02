CREATE TABLE notifications_schema.dispatch_claims (
    dedup_key TEXT PRIMARY KEY,
    expires_at TIMESTAMPTZ NOT NULL
);

CREATE INDEX idx_dispatch_claims_expiry ON notifications_schema.dispatch_claims (expires_at);
