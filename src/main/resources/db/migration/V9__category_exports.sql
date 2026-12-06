CREATE TABLE category_export (
    id uuid PRIMARY KEY,
    source_wallet_id uuid NOT NULL REFERENCES wallet (id),
    author_user_id uuid NOT NULL REFERENCES app_user (id),
    token_hash char(64) NOT NULL UNIQUE,
    snapshot jsonb NOT NULL,
    created_at timestamptz NOT NULL,
    expires_at timestamptz NOT NULL,
    revoked_at timestamptz,
    CHECK (expires_at > created_at)
);

CREATE INDEX category_export_source_idx ON category_export (source_wallet_id);
