CREATE TABLE series_revision (
    id uuid PRIMARY KEY,
    wallet_id uuid NOT NULL,
    series_id uuid NOT NULL,
    start_index integer NOT NULL CHECK (start_index > 0),
    action varchar(8) NOT NULL CHECK (action IN ('EDIT', 'CANCEL')),
    amount numeric(19,2) CHECK (amount > 0),
    anchor_date date,
    interval_unit varchar(5) CHECK (interval_unit IN ('MONTH', 'YEAR')),
    interval_count integer CHECK (interval_count > 0),
    created_at timestamptz NOT NULL DEFAULT now(),
    FOREIGN KEY (wallet_id, series_id) REFERENCES transaction_series (wallet_id, id),
    CHECK (action <> 'EDIT' OR (amount IS NOT NULL AND anchor_date IS NOT NULL
           AND interval_unit IS NOT NULL AND interval_count IS NOT NULL))
);

CREATE INDEX series_revision_lookup_idx
    ON series_revision (wallet_id, series_id, start_index, created_at, id);
