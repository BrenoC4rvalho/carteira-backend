CREATE TABLE series_price_change (
    wallet_id uuid NOT NULL,
    series_id uuid NOT NULL,
    revision_number bigint NOT NULL,
    first_occurrence_index integer NOT NULL CHECK (first_occurrence_index > 0),
    first_occurrence_date date NOT NULL,
    previous_amount numeric(19,2) NOT NULL,
    new_amount numeric(19,2) NOT NULL,
    active boolean NOT NULL DEFAULT true,
    created_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (wallet_id, series_id, revision_number),
    FOREIGN KEY (wallet_id, series_id) REFERENCES transaction_series (wallet_id, id)
);

CREATE INDEX series_price_change_due_idx
    ON series_price_change (wallet_id, first_occurrence_date)
    WHERE active;

CREATE TABLE wallet_processing_cursor (
    wallet_id uuid PRIMARY KEY REFERENCES wallet (id),
    last_processed_date date NOT NULL
);
