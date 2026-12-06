CREATE TABLE audit_event (
    id uuid PRIMARY KEY,
    actor_user_id uuid NOT NULL,
    wallet_id uuid,
    action varchar(100) NOT NULL,
    target_type varchar(100) NOT NULL,
    target_id uuid,
    changes jsonb NOT NULL DEFAULT '{}'::jsonb,
    occurred_at timestamptz NOT NULL
);

CREATE INDEX audit_event_wallet_occurred_idx
    ON audit_event (wallet_id, occurred_at DESC);
