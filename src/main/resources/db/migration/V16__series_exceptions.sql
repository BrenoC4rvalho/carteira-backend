CREATE TABLE series_exception (
    wallet_id uuid NOT NULL,
    series_id uuid NOT NULL,
    occurrence_index integer NOT NULL CHECK (occurrence_index > 0),
    action varchar(8) NOT NULL CHECK (action IN ('EDIT', 'CANCEL')),
    amount numeric(19,2) CHECK (amount > 0),
    planned_date date,
    updated_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (wallet_id, series_id, occurrence_index),
    FOREIGN KEY (wallet_id, series_id) REFERENCES transaction_series (wallet_id, id),
    CHECK (action <> 'CANCEL' OR (amount IS NULL AND planned_date IS NULL))
);
