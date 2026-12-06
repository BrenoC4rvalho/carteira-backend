CREATE TABLE bank_entry (
    id uuid PRIMARY KEY,
    wallet_id uuid NOT NULL,
    account_id uuid NOT NULL,
    entry_type varchar(24) NOT NULL,
    delta numeric(19,2) NOT NULL,
    effective_date date NOT NULL,
    reference_type varchar(40) NOT NULL,
    reference_id uuid NOT NULL,
    actor_user_id uuid NOT NULL REFERENCES app_user (id),
    created_at timestamptz NOT NULL DEFAULT now(),
    FOREIGN KEY (wallet_id, account_id) REFERENCES bank_account (wallet_id, id),
    UNIQUE (wallet_id, account_id, reference_type, reference_id, entry_type)
);

CREATE INDEX bank_entry_balance_idx
    ON bank_entry (wallet_id, account_id, effective_date, id);
