CREATE TABLE idempotency_record (
    actor_user_id uuid NOT NULL REFERENCES app_user (id),
    wallet_id uuid NOT NULL REFERENCES wallet (id),
    operation varchar(100) NOT NULL,
    idempotency_key varchar(200) NOT NULL,
    payload_hash char(64) NOT NULL,
    response_status integer,
    response_body text,
    completed_at timestamptz,
    PRIMARY KEY (actor_user_id, wallet_id, operation, idempotency_key),
    CHECK ((response_status IS NULL AND completed_at IS NULL)
        OR (response_status IS NOT NULL AND completed_at IS NOT NULL))
);
