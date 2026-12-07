CREATE TABLE transaction_series (
    id uuid PRIMARY KEY,
    wallet_id uuid NOT NULL REFERENCES wallet (id),
    description varchar(255) NOT NULL,
    kind varchar(8) NOT NULL CHECK (kind IN ('INCOME', 'EXPENSE')),
    mode varchar(16) NOT NULL CHECK (mode IN ('INSTALLMENTS', 'RECURRING')),
    amount numeric(19,2) NOT NULL CHECK (amount > 0),
    first_date date NOT NULL,
    interval_unit varchar(5) NOT NULL CHECK (interval_unit IN ('MONTH', 'YEAR')),
    interval_count integer NOT NULL CHECK (interval_count > 0),
    occurrence_count integer CHECK (occurrence_count BETWEEN 1 AND 360),
    until_date date,
    goal_code varchar(32),
    category_id uuid,
    subcategory_id uuid,
    suggested_account_id uuid,
    version bigint NOT NULL DEFAULT 0,
    cancelled_at timestamptz,
    created_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (wallet_id, id),
    CHECK (mode <> 'INSTALLMENTS' OR occurrence_count IS NOT NULL),
    CHECK (mode <> 'RECURRING' OR occurrence_count IS NOT NULL OR until_date IS NULL
           OR until_date >= first_date),
    CHECK (kind <> 'EXPENSE' OR goal_code IS NOT NULL),
    CHECK (subcategory_id IS NULL OR category_id IS NOT NULL),
    FOREIGN KEY (wallet_id, category_id) REFERENCES category (wallet_id, id),
    FOREIGN KEY (wallet_id, category_id, subcategory_id)
        REFERENCES subcategory (wallet_id, category_id, id),
    FOREIGN KEY (wallet_id, suggested_account_id)
        REFERENCES bank_account (wallet_id, id)
);

ALTER TABLE cash_transaction
    ADD COLUMN series_id uuid,
    ADD COLUMN occurrence_index integer,
    ADD CONSTRAINT cash_series_index_pair CHECK
        ((series_id IS NULL AND occurrence_index IS NULL)
         OR (series_id IS NOT NULL AND occurrence_index > 0)),
    ADD CONSTRAINT cash_series_wallet_fk FOREIGN KEY (wallet_id, series_id)
        REFERENCES transaction_series (wallet_id, id),
    ADD CONSTRAINT cash_series_occurrence_unique
        UNIQUE (wallet_id, series_id, occurrence_index);

CREATE INDEX transaction_series_wallet_date_idx
    ON transaction_series (wallet_id, first_date, id);
