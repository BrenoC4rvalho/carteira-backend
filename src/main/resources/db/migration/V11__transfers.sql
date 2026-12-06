CREATE TABLE bank_transfer (
    id uuid PRIMARY KEY,
    wallet_id uuid NOT NULL REFERENCES wallet (id),
    source_account_id uuid NOT NULL,
    destination_account_id uuid NOT NULL,
    amount numeric(19,2) NOT NULL CHECK (amount > 0),
    effective_date date NOT NULL,
    actor_user_id uuid NOT NULL REFERENCES app_user (id),
    created_at timestamptz NOT NULL DEFAULT now(),
    reversed_at timestamptz,
    reversal_date date,
    UNIQUE (wallet_id, id),
    CHECK (source_account_id <> destination_account_id),
    CHECK ((reversed_at IS NULL) = (reversal_date IS NULL)),
    FOREIGN KEY (wallet_id, source_account_id) REFERENCES bank_account (wallet_id, id),
    FOREIGN KEY (wallet_id, destination_account_id) REFERENCES bank_account (wallet_id, id)
);

CREATE INDEX bank_transfer_wallet_date_idx
    ON bank_transfer (wallet_id, effective_date, id);
