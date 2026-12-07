CREATE TABLE cash_settlement (
    id uuid PRIMARY KEY,
    wallet_id uuid NOT NULL,
    transaction_id uuid NOT NULL,
    account_id uuid NOT NULL,
    amount numeric(19,2) NOT NULL CHECK (amount > 0),
    effective_date date NOT NULL,
    actor_user_id uuid NOT NULL REFERENCES app_user (id),
    created_at timestamptz NOT NULL DEFAULT now(),
    reversed_at timestamptz,
    reversal_date date,
    replacement_for_id uuid,
    UNIQUE (wallet_id, id),
    CHECK ((reversed_at IS NULL) = (reversal_date IS NULL)),
    FOREIGN KEY (wallet_id, transaction_id) REFERENCES cash_transaction (wallet_id, id),
    FOREIGN KEY (wallet_id, account_id) REFERENCES bank_account (wallet_id, id),
    FOREIGN KEY (wallet_id, replacement_for_id) REFERENCES cash_settlement (wallet_id, id)
);

CREATE INDEX cash_settlement_transaction_idx
    ON cash_settlement (wallet_id, transaction_id, effective_date, id);
