CREATE TABLE wallet_member (
    wallet_id uuid NOT NULL REFERENCES wallet (id),
    user_id uuid NOT NULL REFERENCES app_user (id),
    joined_at timestamptz NOT NULL,
    PRIMARY KEY (wallet_id, user_id)
);

CREATE INDEX wallet_member_user_idx ON wallet_member (user_id, wallet_id);
